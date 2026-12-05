package com.shopkart.order.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.order.client.ProductCatalog;
import com.shopkart.order.client.ProductCatalog.ProductSummary;
import com.shopkart.order.client.UserDirectory;
import com.shopkart.order.dao.cartDao;
import com.shopkart.order.dao.cartProductDao;
import com.shopkart.order.dto.CartResponse;
import com.shopkart.order.model.Cart;
import com.shopkart.order.model.CartProduct;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.OrderItem;
import com.shopkart.order.model.ShippingAddress;

/**
 * Shopping cart operations.
 *
 * <p>Every method takes the owning user id, which callers must resolve from the
 * authenticated principal. There is no way to address another customer's cart.
 *
 * <p>A cart line holds only a product id and a quantity. Name, price, photo and
 * stock belong to Product and are read through {@link ProductCatalog} each time
 * they are needed, so the cart always shows today's price.
 */
@Service
public class cartService {

    private final cartDao cartDao;
    private final cartProductDao cartProductDao;
    private final ProductCatalog productCatalog;
    private final UserDirectory userDirectory;
    private final OrderService orderService;

    private final TransactionTemplate transactions;

    public cartService(cartDao cartDao, cartProductDao cartProductDao, ProductCatalog productCatalog,
            UserDirectory userDirectory, OrderService orderService, TransactionTemplate transactions) {
        this.transactions = transactions;
        this.cartDao = cartDao;
        this.cartProductDao = cartProductDao;
        this.productCatalog = productCatalog;
        this.userDirectory = userDirectory;
        this.orderService = orderService;
    }

    @Transactional
    public Cart getOrCreateCart(int userId) {
        return cartDao.findByCustomerId(userId).orElseGet(() -> {
            if (userDirectory.findUsers(List.of(userId)).isEmpty()) {
                throw ResourceNotFoundException.of("User", userId);
            }
            return cartDao.save(new Cart(userId));
        });
    }

    @Transactional(readOnly = true)
    public Cart getCart(int userId) {
        return cartDao.findByCustomerId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("No cart for the current user."));
    }

    @Transactional(readOnly = true)
    public List<CartProduct> getItems(int userId) {
        return cartDao.findByCustomerId(userId)
                .map(Cart::getItems)
                .orElseGet(ArrayList::new);
    }

    /**
     * The caller's cart as the storefront shows it, creating an empty one on
     * first use. Prices, names, photos and stock are read live from Product.
     */
    @Transactional
    public CartResponse view(int userId) {
        Cart cart = getOrCreateCart(userId);
        List<Integer> productIds = cart.getItems().stream().map(CartProduct::getProductId).toList();
        Map<Integer, ProductSummary> products = productIds.isEmpty() ? Map.of()
                : productCatalog.findProducts(productIds).stream()
                        .collect(Collectors.toMap(ProductSummary::id, Function.identity()));
        return CartResponse.from(cart, products);
    }

    /**
     * Adds a product, accumulating onto any existing line for that product.
     */
    @Transactional
    public CartProduct addItem(int userId, int productId, int quantity) {
        if (quantity <= 0) {
            throw new BusinessRuleException("Quantity must be at least 1.");
        }
        Cart cart = getOrCreateCart(userId);
        ProductSummary product = requireProduct(productId);

        CartProduct existing = cartProductDao.findByCartIdAndProductId(cart.getId(), productId).orElse(null);
        int newQuantity = existing == null ? quantity : existing.getQuantity() + quantity;
        assertStock(product, newQuantity);

        if (existing != null) {
            existing.setQuantity(newQuantity);
            return cartProductDao.save(existing);
        }
        return cartProductDao.save(new CartProduct(cart, productId, quantity));
    }

    @Transactional
    public CartProduct updateQuantity(int userId, int productId, int quantity) {
        if (quantity <= 0) {
            throw new BusinessRuleException("Quantity must be at least 1. Remove the item instead.");
        }
        Cart cart = getCart(userId);
        CartProduct item = cartProductDao.findByCartIdAndProductId(cart.getId(), productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product " + productId + " is not in the cart."));
        assertStock(requireProduct(productId), quantity);
        item.setQuantity(quantity);
        return cartProductDao.save(item);
    }

    /**
     * Removes a product from the cart.
     *
     * <p>The line is removed from the cart's own collection rather than deleted
     * directly. {@code Cart.items} cascades ALL, so while the loaded cart still
     * holds the line, a delete of that row is undone by the cascade at flush
     * time: the API answered "Item removed", the row stayed, and the Delete
     * button in the cart appeared to do nothing. Taking it out of the
     * collection lets orphanRemoval do the deletion, which cannot be undone by
     * the parent.
     */
    @Transactional
    public void removeItem(int userId, int productId) {
        Cart cart = getCart(userId);
        CartProduct item = cart.getItems().stream()
                .filter(line -> line.getProductId() == productId)
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Product " + productId + " is not in the cart."));
        cart.getItems().remove(item);
        cartDao.save(cart);
    }

    /** Empties the cart. Same reasoning as {@link #removeItem}. */
    @Transactional
    public void clear(int userId) {
        cartDao.findByCustomerId(userId).ifPresent(cart -> {
            cart.getItems().clear();
            cartDao.save(cart);
        });
    }

    /**
     * Converts the cart into an order and empties it.
     *
     * <p>Stock validation and decrement happen when {@code OrderService} reserves
     * the stock, so nothing here checks it first.
     *
     * <p>The address must belong to the caller. It is resolved before anything
     * else so a bad address id fails without touching stock.
     */
    public Order checkout(int userId, int addressId) {
        ShippingAddress shipping = userDirectory.requireAddress(userId, addressId).toShippingAddress();
        List<OrderItem> orderItems = transactions.execute(status -> {
            List<CartProduct> cartItems = getCart(userId).getItems();
            if (cartItems.isEmpty()) {
                throw new BusinessRuleException("Cannot check out an empty cart.");
            }
            List<OrderItem> lines = new ArrayList<>();
            for (CartProduct cartItem : cartItems) {
                lines.add(new OrderItem(cartItem.getProductId(), cartItem.getQuantity()));
            }
            return lines;
        });

        // Not inside a transaction of its own: creating the order calls Product,
        // and commits in steps around that call (see OrderService.createOrder).
        Order order = orderService.createOrder(userId, orderItems, shipping);

        // Emptied through the cart, not by deleting the rows: see removeItem.
        transactions.executeWithoutResult(status -> {
            Cart cart = getCart(userId);
            cart.getItems().clear();
            cartDao.save(cart);
        });
        return order;
    }

    private ProductSummary requireProduct(int productId) {
        return productCatalog.findProducts(List.of(productId)).stream()
                .findFirst()
                .orElseThrow(() -> ResourceNotFoundException.of("Product", productId));
    }

    private void assertStock(ProductSummary product, int requested) {
        if (product.quantity() < requested) {
            throw new BusinessRuleException("Only " + product.quantity() + " of "
                    + product.name() + " available.");
        }
    }
}

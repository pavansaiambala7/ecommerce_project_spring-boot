package com.shopkart.order.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.shopkart.order.client.ProductCatalog.ProductSummary;
import com.shopkart.order.model.Cart;
import com.shopkart.order.model.CartProduct;

public class CartResponse {

    private int cartId;
    private List<Item> items;
    private BigDecimal total;
    private int itemCount;

    public CartResponse() {
    }

    /**
     * @param products the live details of the products in the cart, by id. A line
     *                 whose product has since been deleted is left out: there is
     *                 nothing to show or charge for it, and checkout would refuse
     *                 it. The foreign key that used to make this impossible
     *                 crossed a service boundary and is gone.
     */
    public static CartResponse from(Cart cart, Map<Integer, ProductSummary> products) {
        List<Item> items = cart.getItems().stream()
                .map(line -> Item.from(line, products.get(line.getProductId())))
                .filter(Objects::nonNull)
                .toList();
        CartResponse dto = new CartResponse();
        dto.cartId = cart.getId();
        dto.items = items;
        dto.total = items.stream().map(Item::getLineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        dto.itemCount = items.stream().mapToInt(Item::getQuantity).sum();
        return dto;
    }

    public int getCartId() {
        return cartId;
    }

    public void setCartId(int cartId) {
        this.cartId = cartId;
    }

    public List<Item> getItems() {
        return items;
    }

    public void setItems(List<Item> items) {
        this.items = items;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public void setTotal(BigDecimal total) {
        this.total = total;
    }

    public int getItemCount() {
        return itemCount;
    }

    public void setItemCount(int itemCount) {
        this.itemCount = itemCount;
    }

    public static class Item {

        private int productId;
        private String productName;
        private String image;
        private BigDecimal unitPrice;
        private int quantity;
        private BigDecimal lineTotal;
        private boolean inStock;

        static Item from(CartProduct cartProduct, ProductSummary product) {
            if (product == null) {
                return null;
            }
            Item item = new Item();
            item.productId = cartProduct.getProductId();
            item.productName = product.name();
            item.image = product.imageUrl();
            item.unitPrice = product.price();
            item.quantity = cartProduct.getQuantity();
            item.lineTotal = product.price().multiply(BigDecimal.valueOf(cartProduct.getQuantity()));
            item.inStock = product.quantity() >= cartProduct.getQuantity();
            return item;
        }

        public int getProductId() {
            return productId;
        }

        public void setProductId(int productId) {
            this.productId = productId;
        }

        public String getProductName() {
            return productName;
        }

        public void setProductName(String productName) {
            this.productName = productName;
        }

        public String getImage() {
            return image;
        }

        public void setImage(String image) {
            this.image = image;
        }

        public BigDecimal getUnitPrice() {
            return unitPrice;
        }

        public void setUnitPrice(BigDecimal unitPrice) {
            this.unitPrice = unitPrice;
        }

        public int getQuantity() {
            return quantity;
        }

        public void setQuantity(int quantity) {
            this.quantity = quantity;
        }

        public BigDecimal getLineTotal() {
            return lineTotal;
        }

        public void setLineTotal(BigDecimal lineTotal) {
            this.lineTotal = lineTotal;
        }

        public boolean isInStock() {
            return inStock;
        }

        public void setInStock(boolean inStock) {
            this.inStock = inStock;
        }
    }
}

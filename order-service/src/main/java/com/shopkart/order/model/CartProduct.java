package com.shopkart.order.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.Table;

/**
 * One line of a cart: a product id and how many.
 *
 * <p>The product is referenced by the id inside the composite key only. Its
 * name, price, photo and stock belong to the Product service and are read fresh
 * whenever the cart is shown, which is why there is no line-total method here
 * any more: the price is not this entity's to know.
 */
@Entity
@Table(name = "cart_product")
public class CartProduct {

    @EmbeddedId
    private CartProductId id;

    @ManyToOne(fetch = FetchType.LAZY)
    @MapsId("cartId")
    @JoinColumn(name = "cart_id")
    @JsonIgnore
    private Cart cart;

    /** Added in V7; the join table previously had no way to hold more than one. */
    @Column(nullable = false)
    private int quantity = 1;

    public CartProduct() {}

    public CartProduct(Cart cart, int productId, int quantity) {
        this.cart = cart;
        this.quantity = quantity;
        this.id = new CartProductId(cart.getId(), productId);
    }

    public int getProductId() {
        return id.getProductId();
    }

    public CartProductId getId() {
        return id;
    }

    public void setId(CartProductId id) {
        this.id = id;
    }

    public Cart getCart() {
        return cart;
    }

    public void setCart(Cart cart) {
        this.cart = cart;
    }

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        this.quantity = quantity;
    }
}

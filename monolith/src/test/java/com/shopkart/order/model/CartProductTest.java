package com.shopkart.order.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A cart line identifies its product by id. It used to hold the Product entity;
 * products now belong to another service, so the id inside the composite key is
 * the whole reference, and these check that it is set and read back correctly.
 */
class CartProductTest {

    @Test
    void testConstructorAndGetters() {
        Cart cart = new Cart();
        cart.setId(1);

        CartProduct cartProduct = new CartProduct(cart, 100, 3);

        assertNotNull(cartProduct.getId(), "CartProductId should not be null");
        assertEquals(1, cartProduct.getId().getCartId(), "Cart ID should match");
        assertEquals(100, cartProduct.getId().getProductId(), "Product ID should match");
        assertEquals(100, cartProduct.getProductId(), "Product ID should be readable from the line");

        assertEquals(cart, cartProduct.getCart(), "Cart should match");
        assertEquals(3, cartProduct.getQuantity(), "Quantity should match");
    }

    @Test
    void testSetters() {
        CartProduct cartProduct = new CartProduct();

        Cart cart = new Cart();
        cart.setId(2);

        cartProduct.setCart(cart);
        cartProduct.setId(new CartProductId(cart.getId(), 200));

        assertEquals(2, cartProduct.getId().getCartId());
        assertEquals(200, cartProduct.getId().getProductId());
        assertEquals(200, cartProduct.getProductId());
        assertEquals(cart, cartProduct.getCart());
    }
}

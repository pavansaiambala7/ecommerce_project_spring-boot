package com.shopkart.order.dao;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.shopkart.order.model.CartProduct;
import com.shopkart.order.model.CartProductId;
import com.shopkart.product.model.Product;

@Repository
public interface cartProductDao extends JpaRepository<CartProduct, CartProductId> {

    Optional<CartProduct> findByCartIdAndProductId(int cartId, int productId);

    List<CartProduct> findByCartId(int cartId);

    void deleteByCartId(int cartId);

    @Query("SELECT cp.product FROM CartProduct cp WHERE cp.cart.id = :cartId")
    List<Product> getProductByCartID(@Param("cartId") Integer cartId);
}

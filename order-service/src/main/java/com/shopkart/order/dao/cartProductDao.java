package com.shopkart.order.dao;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.shopkart.order.model.CartProduct;
import com.shopkart.order.model.CartProductId;

@Repository
public interface cartProductDao extends JpaRepository<CartProduct, CartProductId> {

    /**
     * Written out rather than derived from the name. Derivation used to reach the
     * product id through the line's Product association; that association crossed a
     * service boundary and is gone, and the id now lives only in the composite key.
     */
    @Query("SELECT cp FROM CartProduct cp WHERE cp.id.cartId = :cartId AND cp.id.productId = :productId")
    Optional<CartProduct> findByCartIdAndProductId(@Param("cartId") int cartId, @Param("productId") int productId);

    List<CartProduct> findByCartId(int cartId);

    void deleteByCartId(int cartId);
}

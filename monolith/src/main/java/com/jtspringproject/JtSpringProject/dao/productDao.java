package com.jtspringproject.JtSpringProject.dao;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import com.jtspringproject.JtSpringProject.models.Product;

import jakarta.persistence.LockModeType;

@Repository
public interface productDao extends JpaRepository<Product, Integer> {

    /**
     * Category is LAZY, so every read path that renders a category name must
     * fetch it up front. This also removes the N+1 select the product list
     * previously issued.
     */
    @Override
    @EntityGraph(attributePaths = "category")
    List<Product> findAll();

    @Override
    @EntityGraph(attributePaths = "category")
    Page<Product> findAll(Pageable pageable);

    @Override
    @EntityGraph(attributePaths = "category")
    Optional<Product> findById(Integer id);

    /**
     * Locks the product row for the duration of the transaction so concurrent
     * checkouts cannot both pass the stock check and oversell.
     *
     * <p>Deliberately <em>without</em> {@code @EntityGraph}, which this method
     * carried until it was found to be overselling. Fetching the category joins
     * product to category, PostgreSQL refuses {@code FOR UPDATE} on the nullable
     * side of an outer join, and Hibernate therefore cannot lock inline. It falls
     * back to follow-on locking instead - reading the row, then issuing a
     * separate {@code select product_id from product where product_id=? for
     * update}. That second statement takes the lock but does not re-read
     * quantity, so the stock check runs against a value loaded before any lock
     * was held: two checkouts both see the last unit and both succeed.
     *
     * <p>With no join, Hibernate emits one statement that reads and locks
     * together, which is the whole point. {@code OrderConcurrencyTest} fails if
     * the annotation comes back.
     *
     * <p>The returned product's category is lazy. Nothing on the order path
     * reads it; a fetch added here to make one caller convenient would silently
     * restore the bug.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Product> findWithLockById(Integer id);

    default List<Product> getProducts() {
        return findAll();
    }

    default Product addProduct(Product product) {
        return save(product);
    }

    default Product getProduct(int id) {
        return findById(id).orElse(null);
    }

    default Product updateProduct(Product product) {
        return save(product);
    }

    default boolean deleteProduct(int id) {
        if (existsById(id)) {
            deleteById(id);
            return true;
        }
        return false;
    }
}

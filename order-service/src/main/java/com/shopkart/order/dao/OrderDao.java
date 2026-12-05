package com.shopkart.order.dao;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.shopkart.order.model.Order;

@Repository
public interface OrderDao extends JpaRepository<Order, Integer> {

    /** Associations are LAZY, so API read paths fetch what they serialise. */
    @EntityGraph(attributePaths = { "items" })
    Optional<Order> findWithItemsById(int id);

    @EntityGraph(attributePaths = { "items" })
    List<Order> findByCustomerIdOrderByCreatedAtDesc(int customerId);

    Page<Order> findByCustomerId(int customerId, Pageable pageable);

    List<Order> findByStatus(Order.OrderStatus status);

    boolean existsByIdAndCustomerId(int id, int customerId);

    /** RESERVING orders older than the cutoff: checkouts that never heard back from Product. */
    @Query("select o.id from Order o where o.status = :status and o.createdAt < :cutoff")
    List<Integer> findByStatusCreatedBefore(@Param("status") Order.OrderStatus status,
            @Param("cutoff") java.time.LocalDateTime cutoff);

    default List<Integer> findStalledReservations(java.time.LocalDateTime cutoff) {
        return findByStatusCreatedBefore(Order.OrderStatus.RESERVING, cutoff);
    }
}

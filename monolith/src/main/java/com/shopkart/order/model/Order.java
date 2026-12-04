package com.shopkart.order.model;

import com.shopkart.user.model.User;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_id", nullable = false)
    private User customer;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<OrderItem> items = new ArrayList<>();

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrderStatus status = OrderStatus.CREATED;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** Null only for orders placed before delivery addresses existed. */
    @Embedded
    private ShippingAddress shippingAddress;

    public enum OrderStatus {
        CREATED, PAID, FAILED, SHIPPED, DELIVERED, CANCELLED, REFUNDED;

        /** Terminal states cannot transition further. */
        public boolean isTerminal() {
            return this == DELIVERED || this == CANCELLED || this == REFUNDED;
        }

        /** Stock has been committed to the customer in these states. */
        public boolean holdsStock() {
            return this == CREATED || this == PAID || this == SHIPPED || this == DELIVERED;
        }

        /**
         * Whether an order may move from this status to {@code next}.
         *
         * <p>An order's status is not a free-form field: it decides whether
         * stock is held, whether money is owed and whether anything may still
         * happen to it. Without this, the admin endpoint would accept any
         * value, and the damaging move is not the obviously silly one like
         * DELIVERED back to CREATED - it is CANCELLED to PAID. Cancelling
         * returns the units to the catalogue, and re-activating the order does
         * not take them again, so the catalogue ends up advertising stock that
         * is already committed.
         *
         * <p>Returning to a stock-holding state from a terminal one is
         * therefore never allowed. Re-selling an order means placing a new one.
         */
        public boolean canTransitionTo(OrderStatus next) {
            return switch (this) {
                // Payment can succeed, fail, or the customer can give up.
                case CREATED -> next == PAID || next == FAILED || next == CANCELLED;
                // A failed payment may be retried; the stock was released when
                // it failed and createOrder takes it again on a fresh attempt.
                case FAILED -> next == PAID || next == CANCELLED;
                // Paid but not yet dispatched: still cancellable, and
                // refundable without a dispatch having happened.
                case PAID -> next == SHIPPED || next == REFUNDED || next == CANCELLED;
                // Once it is with the courier the only outcome modelled here is
                // delivery. Returns are a separate flow this schema does not have.
                case SHIPPED -> next == DELIVERED;
                case DELIVERED, CANCELLED, REFUNDED -> false;
            };
        }
    }

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
        this.updatedAt = this.createdAt;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    public Order() {}

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public User getCustomer() {
        return customer;
    }

    public void setCustomer(User customer) {
        this.customer = customer;
    }

    public List<OrderItem> getItems() {
        return items;
    }

    public void setItems(List<OrderItem> items) {
        this.items = items;
    }

    public void addItem(OrderItem item) {
        items.add(item);
        item.setOrder(this);
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public void setTotalAmount(BigDecimal totalAmount) {
        this.totalAmount = totalAmount;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public ShippingAddress getShippingAddress() {
        return shippingAddress;
    }

    public void setShippingAddress(ShippingAddress shippingAddress) {
        this.shippingAddress = shippingAddress;
    }
}

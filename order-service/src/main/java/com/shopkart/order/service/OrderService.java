package com.shopkart.order.service;

import java.math.BigDecimal;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.order.client.PaymentNotifications;
import com.shopkart.order.client.StockReservations;
import com.shopkart.order.client.StockReservations.ReservedLine;
import com.shopkart.order.client.UserDirectory;
import com.shopkart.order.dao.OrderDao;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.OrderItem;
import com.shopkart.order.model.ShippingAddress;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    /** What other services may know about an order. Shaped like GET /internal/orders/{id}. */
    public record OrderSummary(int id, int customerId, String status, BigDecimal totalAmount, int itemCount) {
    }

    private final OrderDao orderDao;
    private final UserDirectory userDirectory;
    private final StockReservations stockReservations;
    private final TransactionTemplate transactions;
    private final PaymentNotifications paymentNotifications;

    public OrderService(OrderDao orderDao, UserDirectory userDirectory, StockReservations stockReservations,
            TransactionTemplate transactions, PaymentNotifications paymentNotifications) {
        this.paymentNotifications = paymentNotifications;
        this.orderDao = orderDao;
        this.userDirectory = userDirectory;
        this.stockReservations = stockReservations;
        this.transactions = transactions;
    }

    public Order createOrder(int userId, List<OrderItem> items) {
        return createOrder(userId, items, null);
    }

    /**
     * @param shipping a copy of the delivery address, frozen onto the order; may
     *                 be null only for API clients that manage delivery elsewhere
     */
    public Order createOrder(int userId, List<OrderItem> items, ShippingAddress shipping) {
        if (items == null || items.isEmpty()) {
            throw new BusinessRuleException("An order must contain at least one item.");
        }
        if (userDirectory.findUsers(List.of(userId)).isEmpty()) {
            throw ResourceNotFoundException.of("User", userId);
        }
        for (OrderItem item : items) {
            if (item.getQuantity() <= 0) {
                throw new BusinessRuleException("Item quantity must be greater than zero.");
            }
        }

        // Step 1, committed on its own: the order exists, as RESERVING, before
        // any stock is asked for. The reservation is keyed by its id, and holding
        // a database transaction open across a call to another service would tie
        // up a connection and a row lock for as long as that service took.
        Order pending = new Order();
        pending.setCustomerId(userId);
        pending.setStatus(Order.OrderStatus.RESERVING);
        pending.setShippingAddress(shipping);
        int orderId = transactions.execute(status -> orderDao.save(pending)).getId();

        // Step 2: Product takes the stock for every line or for none.
        List<ReservedLine> reserved;
        try {
            reserved = stockReservations.reserve(orderId, items.stream()
                    .map(item -> new StockReservations.Line(item.getProductId(), item.getQuantity()))
                    .toList());
        } catch (BusinessRuleException | ResourceNotFoundException refused) {
            // Product said no and took nothing. The order never existed as far as
            // the shopper is concerned, exactly as when this was one transaction
            // that rolled back.
            transactions.executeWithoutResult(status -> orderDao.deleteById(orderId));
            throw refused;
        }
        // Product unreachable: the exception propagates and the order stays
        // RESERVING; the sweeper releases whatever may have been taken and
        // cancels it. A retry of the checkout makes a new order.

        // Step 3: price the lines from the snapshot Product took with the stock.
        return transactions.execute(status -> {
            // With its items: the caller renders them after this transaction ends.
            Order order = orderDao.findWithItemsById(orderId)
                    .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
            BigDecimal total = BigDecimal.ZERO;
            for (int i = 0; i < items.size(); i++) {
                OrderItem item = items.get(i);
                ReservedLine line = reserved.get(i);
                // Price, name and photo as they were when the stock was taken: the
                // order records what was bought, whatever the catalogue does later.
                item.setPrice(line.unitPrice());
                item.setProductName(line.name());
                item.setImageUrl(line.imageUrl());
                order.addItem(item);
                total = total.add(item.getLineTotal());
            }
            order.setTotalAmount(total);
            order.setStatus(Order.OrderStatus.CREATED);
            return orderDao.save(order);
        });
    }

    /**
     * Cancels checkouts that never heard back from Product, releasing whatever
     * stock Product may have taken for them. The release goes through the
     * outbox, so it happens even if Product is still down, and once delivered it
     * also stops a late reservation for the same order from taking anything.
     *
     * @return how many orders were cancelled
     */
    /**
     * Cancels orders nobody paid for within {@code olderThan}, returning their
     * stock through the outbox. Before this an abandoned checkout held its units
     * for ever, so a few unpaid carts could make a product look sold out.
     *
     * <p>Only CREATED orders: a paid order is the customer's, and a payment that
     * arrives after its order expired is refused and refunded (bug 1's path).
     *
     * @return how many orders were cancelled
     */
    public int expireUnpaidOrders(java.time.Duration olderThan) {
        List<Integer> unpaid = orderDao.findByStatusCreatedBefore(Order.OrderStatus.CREATED,
                java.time.LocalDateTime.now().minus(olderThan));
        int expired = 0;
        for (int orderId : unpaid) {
            Boolean done = transactions.execute(status -> orderDao.findWithItemsById(orderId)
                    // Cash on delivery is waiting for its courier, not abandoned.
                    .filter(order -> order.getStatus() == Order.OrderStatus.CREATED && !order.isCodConfirmed())
                    .map(order -> {
                        cancelInternal(order);
                        return true;
                    })
                    .orElse(false));
            if (Boolean.TRUE.equals(done)) {
                expired++;
            }
        }
        return expired;
    }

    public int cancelStalledReservations(java.time.Duration olderThan) {
        List<Integer> stalled = orderDao.findStalledReservations(java.time.LocalDateTime.now().minus(olderThan));
        int cancelled = 0;
        for (int orderId : stalled) {
            Boolean done = transactions.execute(status -> orderDao.findById(orderId)
                    .filter(order -> order.getStatus() == Order.OrderStatus.RESERVING)
                    .map(order -> {
                        stockReservations.release(orderId);
                        order.setStatus(Order.OrderStatus.CANCELLED);
                        orderDao.save(order);
                        return true;
                    })
                    .orElse(false));
            if (Boolean.TRUE.equals(done)) {
                cancelled++;
            }
        }
        return cancelled;
    }

    @Transactional(readOnly = true)
    public Order getOrderById(int id) {
        return orderDao.findWithItemsById(id).orElse(null);
    }

    /**
     * Reads an order, enforcing that a non-admin caller owns it. Without this the
     * API let any authenticated user read any order by guessing its id.
     */
    @Transactional(readOnly = true)
    public Order getOrderForCaller(int orderId, int callerId, boolean callerIsAdmin) {
        Order order = orderDao.findWithItemsById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        assertVisible(order, callerId, callerIsAdmin);
        return order;
    }

    @Transactional(readOnly = true)
    public List<Order> getOrdersByUser(int userId) {
        return orderDao.findByCustomerIdOrderByCreatedAtDesc(userId);
    }

    /**
     * Moves an order to a new status, refusing moves that are not legal.
     *
     * <p>Loads the items because leaving a stock-holding status has to return
     * the units. Without that, marking a paid order REFUNDED through this
     * method released the money and kept the stock reserved forever - the
     * cancel path restored it, this one did not, and they disagreed about the
     * same question.
     */
    @Transactional
    public Order updateOrderStatus(int orderId, Order.OrderStatus newStatus) {
        Order order = orderDao.findWithItemsById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        Order.OrderStatus current = order.getStatus();

        // Re-sending the status an order already has is not an error; a retried
        // request should not fail merely because the first one worked.
        if (current == newStatus) {
            return order;
        }
        if (!order.canMoveTo(newStatus)) {
            throw new BusinessRuleException(
                    "An order cannot move from " + current + " to " + newStatus + ".");
        }
        if (current.holdsStock() && !newStatus.holdsStock()) {
            releaseStock(order);
        }

        order.setStatus(newStatus);
        if (newStatus == Order.OrderStatus.DELIVERED && order.isCodConfirmed()) {
            // The courier took the cash on the doorstep; Payment records it as
            // collected in the same commit as the delivery, through the outbox.
            paymentNotifications.codCollected(orderId);
        }
        return orderDao.save(order);
    }

    /**
     * Payment says the shopper chose cash on delivery. The order stays CREATED
     * - nothing is paid - but may now ship, and is not expired for being unpaid.
     * Keyed by the order: a repeat, or one arriving after the order shipped, is
     * a no-op. A cancelled order refuses it.
     */
    @Transactional
    public void recordCodConfirmed(int orderId, int paymentId) {
        Order order = orderDao.findById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        if (order.isCodConfirmed()) {
            return;
        }
        if (order.getStatus() != Order.OrderStatus.CREATED) {
            throw new BusinessRuleException("Order " + orderId + " is " + order.getStatus()
                    + " and can no longer be paid on delivery.");
        }
        order.setCodConfirmed(true);
        orderDao.save(order);
        log.info("Order {} confirmed for cash on delivery (payment {})", orderId, paymentId);
    }

    @Transactional
    public Order cancelOrder(int orderId, int callerId, boolean callerIsAdmin) {
        Order order = orderDao.findWithItemsById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        assertVisible(order, callerId, callerIsAdmin);
        return cancelInternal(order);
    }

    /** Cancellation without an ownership check, for trusted internal callers. */
    @Transactional
    public Order cancelOrder(int orderId) {
        Order order = orderDao.findWithItemsById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        return cancelInternal(order);
    }

    private Order cancelInternal(Order order) {
        if (order.getStatus() == Order.OrderStatus.SHIPPED
                || order.getStatus() == Order.OrderStatus.DELIVERED) {
            throw new BusinessRuleException("Cannot cancel an order that is already " + order.getStatus() + ".");
        }
        if (order.getStatus() == Order.OrderStatus.CANCELLED
                || order.getStatus() == Order.OrderStatus.REFUNDED) {
            throw new BusinessRuleException("Order is already " + order.getStatus() + ".");
        }

        // Only when the order still holds its units. A FAILED order released
        // them when the payment failed, and restoring again here would credit
        // the catalogue twice for stock it only ever took once.
        if (order.getStatus().holdsStock()) {
            releaseStock(order);
        }
        order.setStatus(Order.OrderStatus.CANCELLED);
        return orderDao.save(order);
    }

    // ------------------------------------------------- called by other services

    /** Shaped like GET /internal/orders/{id}. */
    @Transactional(readOnly = true)
    public OrderSummary summary(int orderId) {
        Order order = orderDao.findWithItemsById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        return new OrderSummary(order.getId(), order.getCustomerId(), order.getStatus().name(),
                order.getTotalAmount(), order.getItems().size());
    }

    /**
     * Records that an order has been paid. Shaped like
     * POST /internal/orders/{id}/payment-succeeded.
     *
     * <p>Goes through {@code canTransitionTo}, unlike the monolith's settle(),
     * which set PAID unconditionally and so could re-activate a cancelled order
     * whose stock had already been returned. A refusal is reported, not thrown:
     * the caller's own transaction must not be rolled back by it.
     *
     * @return true when the order is PAID, including when it already was
     */
    @Transactional
    public boolean recordPaymentSucceeded(int orderId, int paymentId) {
        Order order = orderDao.findById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        // A repeat of the same payment's success is a no-op, not a conflict.
        if (order.getStatus() == Order.OrderStatus.PAID) {
            return true;
        }
        if (!order.getStatus().canTransitionTo(Order.OrderStatus.PAID)) {
            log.warn("Payment {} succeeded for order {}, which is {} and cannot become PAID",
                    paymentId, orderId, order.getStatus());
            return false;
        }
        order.setStatus(Order.OrderStatus.PAID);
        orderDao.save(order);
        return true;
    }

    /**
     * Records that an order's payment was refunded. Shaped like
     * POST /internal/orders/{id}/payment-refunded.
     *
     * <p>Deliberately bypasses {@code canTransitionTo}: refunds are issued for
     * SHIPPED and DELIVERED orders too, which the state machine does not allow
     * to become REFUNDED. This keeps what PaymentService.refundPayment did.
     */
    @Transactional
    public void recordPaymentRefunded(int orderId, int paymentId) {
        Order order = orderDao.findWithItemsById(orderId)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
        if (order.getStatus() == Order.OrderStatus.REFUNDED) {
            return;
        }
        if (order.getStatus().holdsStock()) {
            releaseStock(order);
        }
        order.setStatus(Order.OrderStatus.REFUNDED);
        orderDao.save(order);
    }

    /**
     * Returns the order's units to the catalogue. Product locks the rows and
     * ignores a release it has already applied, so this is safe to repeat.
     */
    private void releaseStock(Order order) {
        stockReservations.release(order.getId());
    }

    @Transactional(readOnly = true)
    public List<Order> getAllOrders() {
        return orderDao.findAll();
    }

    private void assertVisible(Order order, int callerId, boolean callerIsAdmin) {
        if (!callerIsAdmin && order.getCustomerId() != callerId) {
            throw new AccessDeniedException("You do not have access to this order.");
        }
    }
}

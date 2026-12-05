package com.shopkart.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Spy;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.exception.ServiceUnavailableException;
import com.shopkart.support.ImmediateTransactions;
import org.springframework.transaction.support.TransactionTemplate;
import com.shopkart.order.client.PaymentNotifications;
import com.shopkart.order.client.StockReservations;
import com.shopkart.order.client.StockReservations.Line;
import com.shopkart.order.client.StockReservations.ReservedLine;
import com.shopkart.order.client.UserDirectory;
import com.shopkart.order.client.UserDirectory.UserSummary;
import com.shopkart.order.dao.OrderDao;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.OrderItem;

/**
 * Order behaviour with User and Product behind their client interfaces.
 *
 * <p>Stock is no longer Order's to read or lock: it is reserved through Product.
 * The tests that used to assert on a product's quantity, or on which repository
 * method read it under lock, therefore assert here that Order delegates to the
 * reservation, while {@code StockReservationServiceTest} asserts the locking and
 * the arithmetic where they now live. {@code OrderConcurrencyTest} covers the
 * whole path against a real database.
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    private static final int OWNER_ID = 1;
    private static final int OTHER_USER_ID = 42;
    private static final int ORDER_ID = 1;

    @Mock
    private OrderDao orderDao;

    @Mock
    private UserDirectory userDirectory;

    @Mock
    private StockReservations stockReservations;

    @Mock
    private PaymentNotifications paymentNotifications;

    /** Runs each step at once; that the steps commit separately is checked against PostgreSQL. */
    @Spy
    private TransactionTemplate transactions = ImmediateTransactions.template();

    @InjectMocks
    private OrderService orderService;

    private Order testOrder;

    @BeforeEach
    void setUp() {
        testOrder = new Order();
        testOrder.setId(ORDER_ID);
        testOrder.setCustomerId(OWNER_ID);
        testOrder.setStatus(Order.OrderStatus.CREATED);
        testOrder.setTotalAmount(new BigDecimal("9.00"));
    }

    private void ownerExists() {
        when(userDirectory.findUsers(List.of(OWNER_ID)))
                .thenReturn(List.of(new UserSummary(OWNER_ID, "testuser", "testuser@example.com")));
    }

    /** The first save assigns an id, as the database would; the reservation is keyed by it. */
    private void savesAssignAnId() {
        Order[] saved = new Order[1];
        when(orderDao.save(any(Order.class))).thenAnswer(i -> {
            Order order = i.getArgument(0);
            if (order.getId() == 0) {
                order.setId(ORDER_ID);
            }
            saved[0] = order;
            return order;
        });
        // The order is read back after the reservation, in a transaction of its own.
        lenient().when(orderDao.findById(ORDER_ID)).thenAnswer(i -> Optional.ofNullable(saved[0]));
        lenient().when(orderDao.findWithItemsById(ORDER_ID)).thenAnswer(i -> Optional.ofNullable(saved[0]));
    }

    private void reservationSucceeds(String unitPrice) {
        when(stockReservations.reserve(eq(ORDER_ID), anyList())).thenAnswer(i -> {
            List<Line> lines = i.getArgument(1);
            return lines.stream()
                    .map(line -> new ReservedLine(line.productId(), line.quantity(), new BigDecimal(unitPrice),
                            "Apple", "https://img/apple.webp"))
                    .toList();
        });
    }

    @Test
    void createOrder_shouldCreateOrderWithValidData() {
        ownerExists();
        savesAssignAnId();
        reservationSucceeds("3.00");

        Order result = orderService.createOrder(OWNER_ID, List.of(new OrderItem(1, 3)));

        assertNotNull(result);
        assertEquals(Order.OrderStatus.CREATED, result.getStatus());
        assertEquals(0, new BigDecimal("9.00").compareTo(result.getTotalAmount()));
        // The stock is taken by Product, for exactly this order's lines.
        verify(stockReservations).reserve(ORDER_ID, List.of(new Line(1, 3)));
        // And the line records what was bought, as it was when bought.
        OrderItem line = result.getItems().get(0);
        assertEquals("Apple", line.getProductName());
        assertEquals("https://img/apple.webp", line.getImageUrl());
        assertEquals(0, new BigDecimal("3.00").compareTo(line.getPrice()));
    }

    /**
     * Money is decimal. With double arithmetic, 3 x 0.10 does not equal 0.30.
     */
    @Test
    void createOrder_shouldTotalExactlyInDecimal() {
        ownerExists();
        savesAssignAnId();
        reservationSucceeds("0.10");

        Order result = orderService.createOrder(OWNER_ID, List.of(new OrderItem(1, 3)));

        assertEquals(0, new BigDecimal("0.30").compareTo(result.getTotalAmount()));
    }

    @Test
    void createOrder_shouldThrowWhenUserNotFound() {
        when(userDirectory.findUsers(List.of(999))).thenReturn(List.of());

        assertThrows(ResourceNotFoundException.class, () ->
                orderService.createOrder(999, List.of(new OrderItem(1, 1))));

        verify(stockReservations, never()).reserve(anyInt(), anyList());
    }

    @Test
    void createOrder_shouldRejectEmptyItemList() {
        assertThrows(BusinessRuleException.class, () -> orderService.createOrder(OWNER_ID, List.of()));
    }

    /**
     * Short stock fails the order. It used to fail before the order was saved;
     * the order is now saved first, as RESERVING, because the reservation is
     * keyed by its id - and deleted again when Product refuses, so no order is
     * left behind. CartIntegrationTest checks the same against PostgreSQL.
     */
    @Test
    void createOrder_shouldThrowWhenInsufficientStock() {
        ownerExists();
        savesAssignAnId();
        when(stockReservations.reserve(eq(ORDER_ID), anyList()))
                .thenThrow(new BusinessRuleException("Insufficient stock for product: Apple (requested 5, available 2)"));

        assertThrows(BusinessRuleException.class, () ->
                orderService.createOrder(OWNER_ID, List.of(new OrderItem(1, 5))));
        verify(orderDao).deleteById(ORDER_ID);
    }

    @Test
    void createOrder_isSavedAsReservingBeforeProductIsAsked() {
        ownerExists();
        savesAssignAnId();
        when(stockReservations.reserve(eq(ORDER_ID), anyList())).thenAnswer(i -> {
            assertEquals(Order.OrderStatus.RESERVING, orderDao.findById(ORDER_ID).orElseThrow().getStatus());
            return List.of(new ReservedLine(1, 1, new BigDecimal("3.00"), "Apple", "img"));
        });

        assertEquals(Order.OrderStatus.CREATED,
                orderService.createOrder(OWNER_ID, List.of(new OrderItem(1, 1))).getStatus());
    }

    /** Product unreachable: the order is kept, RESERVING, for the sweeper - not deleted. */
    @Test
    void createOrder_leavesTheOrderReservingWhenProductCannotBeReached() {
        ownerExists();
        savesAssignAnId();
        when(stockReservations.reserve(eq(ORDER_ID), anyList()))
                .thenThrow(new ServiceUnavailableException("The product service is unavailable."));

        assertThrows(ServiceUnavailableException.class, () ->
                orderService.createOrder(OWNER_ID, List.of(new OrderItem(1, 1))));
        verify(orderDao, never()).deleteById(anyInt());
        assertEquals(Order.OrderStatus.RESERVING, orderDao.findById(ORDER_ID).orElseThrow().getStatus());
    }

    @Test
    void cancelStalledReservations_releasesAndCancelsOnlyOrdersStillReserving() {
        Order stalled = new Order();
        stalled.setId(ORDER_ID);
        stalled.setStatus(Order.OrderStatus.RESERVING);
        Order meanwhileConfirmed = new Order();
        meanwhileConfirmed.setId(ORDER_ID + 1);
        meanwhileConfirmed.setStatus(Order.OrderStatus.CREATED);
        when(orderDao.findStalledReservations(any())).thenReturn(List.of(ORDER_ID, ORDER_ID + 1));
        when(orderDao.findById(ORDER_ID)).thenReturn(Optional.of(stalled));
        when(orderDao.findById(ORDER_ID + 1)).thenReturn(Optional.of(meanwhileConfirmed));

        assertEquals(1, orderService.cancelStalledReservations(java.time.Duration.ofMinutes(2)));

        verify(stockReservations).release(ORDER_ID);
        verify(stockReservations, never()).release(ORDER_ID + 1);
        assertEquals(Order.OrderStatus.CANCELLED, stalled.getStatus());
        assertEquals(Order.OrderStatus.CREATED, meanwhileConfirmed.getStatus());
    }

    /**
     * Stock must never be read and decremented by Order itself: a plain read lets
     * two concurrent checkouts both observe sufficient stock and oversell. It goes
     * through the reservation, which reads under a row lock; that the lock is
     * actually taken is asserted in {@code StockReservationServiceTest}.
     */
    @Test
    void createOrder_shouldReadStockUnderLock() {
        ownerExists();
        savesAssignAnId();
        reservationSucceeds("3.00");

        orderService.createOrder(OWNER_ID, List.of(new OrderItem(1, 1)));

        verify(stockReservations).reserve(ORDER_ID, List.of(new Line(1, 1)));
    }

    @Test
    void getOrderById_shouldReturnOrderWhenExists() {
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        Order result = orderService.getOrderById(ORDER_ID);

        assertNotNull(result);
        assertEquals(ORDER_ID, result.getId());
    }

    @Test
    void getOrdersByUser_shouldReturnUserOrders() {
        when(orderDao.findByCustomerIdOrderByCreatedAtDesc(OWNER_ID)).thenReturn(List.of(testOrder));

        assertEquals(1, orderService.getOrdersByUser(OWNER_ID).size());
    }

    /**
     * Regression: any authenticated caller could read any order by guessing its id.
     */
    @Test
    void getOrderForCaller_shouldRejectSomeoneElsesOrder() {
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertThrows(AccessDeniedException.class, () ->
                orderService.getOrderForCaller(ORDER_ID, OTHER_USER_ID, false));
    }

    @Test
    void getOrderForCaller_shouldAllowAdmin() {
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertNotNull(orderService.getOrderForCaller(ORDER_ID, OTHER_USER_ID, true));
    }

    @Test
    void updateOrderStatus_shouldUpdateStatus() {
        // findWithItemsById, not findById: leaving a stock-holding status has
        // to return the units, so the status change needs the items loaded.
        // OrderStatusTransitionTest covers which moves are legal.
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));
        when(orderDao.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));

        Order result = orderService.updateOrderStatus(ORDER_ID, Order.OrderStatus.PAID);

        assertEquals(Order.OrderStatus.PAID, result.getStatus());
    }

    /** Was asserting the product's quantity went back from 37 to 40. Product owns that now. */
    @Test
    void cancelOrder_shouldCancelAndRestoreStock() {
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));
        when(orderDao.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));

        Order result = orderService.cancelOrder(ORDER_ID);

        assertEquals(Order.OrderStatus.CANCELLED, result.getStatus());
        verify(stockReservations).release(ORDER_ID);
    }

    @Test
    void cancelOrder_shouldThrowWhenAlreadyShipped() {
        testOrder.setStatus(Order.OrderStatus.SHIPPED);
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertThrows(BusinessRuleException.class, () -> orderService.cancelOrder(ORDER_ID));
    }

    @Test
    void cancelOrder_shouldRejectSomeoneElsesOrder() {
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertThrows(AccessDeniedException.class, () ->
                orderService.cancelOrder(ORDER_ID, OTHER_USER_ID, false));

        verify(orderDao, never()).save(any(Order.class));
        verify(stockReservations, never()).release(anyInt());
    }

    @Test
    void cancelOrder_shouldThrowWhenAlreadyCancelled() {
        testOrder.setStatus(Order.OrderStatus.CANCELLED);
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertThrows(BusinessRuleException.class, () -> orderService.cancelOrder(ORDER_ID));
    }

    // ------------------------------------------- operations other services call

    @Test
    void summary_shouldDescribeTheOrderWithoutItsInternals() {
        testOrder.addItem(new OrderItem(1, 2));
        testOrder.addItem(new OrderItem(2, 1));
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        OrderService.OrderSummary summary = orderService.summary(ORDER_ID);

        assertEquals(OWNER_ID, summary.customerId());
        assertEquals("CREATED", summary.status());
        assertEquals(0, new BigDecimal("9.00").compareTo(summary.totalAmount()));
        assertEquals(2, summary.itemCount());
    }

    @Test
    void recordPaymentSucceeded_shouldMarkACreatedOrderPaid() {
        when(orderDao.findById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertTrue(orderService.recordPaymentSucceeded(ORDER_ID, 7));

        assertEquals(Order.OrderStatus.PAID, testOrder.getStatus());
    }

    /** The same payment reported twice is one payment, not a conflict. */
    @Test
    void recordPaymentSucceeded_shouldTreatARepeatAsDone() {
        testOrder.setStatus(Order.OrderStatus.PAID);
        when(orderDao.findById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertTrue(orderService.recordPaymentSucceeded(ORDER_ID, 7));

        verify(orderDao, never()).save(any(Order.class));
    }

    /**
     * A payment for an order cancelled meanwhile must not revive it: its stock has
     * already gone back to the catalogue. Refused by return value, not exception,
     * so the payment's own record is not rolled back with it.
     */
    @Test
    void recordPaymentSucceeded_shouldRefuseToReviveACancelledOrder() {
        testOrder.setStatus(Order.OrderStatus.CANCELLED);
        when(orderDao.findById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertFalse(orderService.recordPaymentSucceeded(ORDER_ID, 7));

        assertEquals(Order.OrderStatus.CANCELLED, testOrder.getStatus());
        verify(orderDao, never()).save(any(Order.class));
    }

    /** Bug 2: a FAILED order no longer holds stock, so a late payment must not revive it. */
    @Test
    void recordPaymentSucceeded_shouldRefuseAFailedOrder() {
        testOrder.setStatus(Order.OrderStatus.FAILED);
        when(orderDao.findById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        assertFalse(orderService.recordPaymentSucceeded(ORDER_ID, 8));

        assertEquals(Order.OrderStatus.FAILED, testOrder.getStatus());
    }

    /** Refunds cover dispatched orders too, which the state machine forbids; this path allows them. */
    @Test
    void recordPaymentRefunded_shouldRefundADeliveredOrderAndReturnItsStock() {
        testOrder.setStatus(Order.OrderStatus.DELIVERED);
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        orderService.recordPaymentRefunded(ORDER_ID, 7);

        assertEquals(Order.OrderStatus.REFUNDED, testOrder.getStatus());
        verify(stockReservations).release(ORDER_ID);
    }

    @Test
    void recordPaymentRefunded_shouldTreatARepeatAsDone() {
        testOrder.setStatus(Order.OrderStatus.REFUNDED);
        when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(testOrder));

        orderService.recordPaymentRefunded(ORDER_ID, 7);

        verify(stockReservations, never()).release(anyInt());
        verify(orderDao, never()).save(any(Order.class));
    }
}

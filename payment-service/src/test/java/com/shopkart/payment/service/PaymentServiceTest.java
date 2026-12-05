package com.shopkart.payment.service;

import com.shopkart.payment.razorpay.RazorpayGateway;

import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.mockito.ArgumentMatchers.anyString;

import static org.mockito.Mockito.doThrow;

import static org.mockito.Mockito.times;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.payment.client.OrderLookup;
import com.shopkart.payment.client.OrderLookup.OrderView;
import com.shopkart.payment.client.OrderPaymentEvents;
import com.shopkart.payment.dao.PaymentDao;
import com.shopkart.payment.model.Payment;

/**
 * Payment behaviour with Order behind its client interfaces.
 *
 * <p>Where these used to assert that the order itself became PAID or REFUNDED,
 * they now assert that Payment tells Order so; whether Order accepts the move is
 * Order's rule and is tested in OrderServiceTest.
 */
@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final int OWNER_ID = 7;
    private static final int OTHER_USER_ID = 99;

    @Mock
    private PaymentDao paymentDao;

    @Mock
    private OrderLookup orderLookup;

    @Mock
    private OrderPaymentEvents orderPaymentEvents;

    @Mock
    private RazorpayGateway gateway;

    @InjectMocks
    private PaymentService paymentService;

    private Payment testPayment;

    @BeforeEach
    void setUp() {
        testPayment = new Payment();
        testPayment.setId(1);
        testPayment.setOrderId(1);
        testPayment.setCustomerId(OWNER_ID);
        testPayment.setAmount(new BigDecimal("25.00"));
        testPayment.setMethod(Payment.PaymentMethod.CARD);
        testPayment.setStatus(Payment.PaymentStatus.SUCCESS);
    }

    private static OrderView order(String status) {
        return new OrderView(1, OWNER_ID, status, new BigDecimal("25.00"), 1);
    }

    @Test
    void processPayment_shouldProcessAndReturnPayment() {
        when(orderLookup.requireOrder(1)).thenReturn(order("CREATED"));
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.empty());
        when(paymentDao.save(any(Payment.class))).thenAnswer(i -> {
            Payment payment = i.getArgument(0);
            payment.setId(5);
            return payment;
        });

        Payment result = paymentService.processPayment(1, Payment.PaymentMethod.CARD, OWNER_ID, false);

        assertNotNull(result);
        assertEquals(Payment.PaymentStatus.SUCCESS, result.getStatus());
        assertEquals(0, new BigDecimal("25.00").compareTo(result.getAmount()));
        assertNotNull(result.getTransactionId());
        assertEquals(OWNER_ID, result.getCustomerId(), "the owner is recorded on the payment");
        // The order becomes PAID because Payment tells Order, for this payment.
        verify(orderPaymentEvents).paymentSucceeded(1, 5);
    }

    /**
     * Bug 5: cash on delivery was recorded as paid the moment the order was
     * placed, and the order became PAID with no money taken. It now waits as
     * PENDING; Order hears the order is COD-confirmed, not that it was paid.
     */
    @Test
    void processPayment_cashOnDeliveryIsPendingUntilCollected() {
        when(orderLookup.requireOrder(1)).thenReturn(order("CREATED"));
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.empty());
        when(paymentDao.save(any(Payment.class))).thenAnswer(i -> {
            Payment payment = i.getArgument(0);
            payment.setId(6);
            return payment;
        });

        Payment result = paymentService.processPayment(1, Payment.PaymentMethod.COD, OWNER_ID, false);

        assertEquals(Payment.PaymentStatus.PENDING, result.getStatus());
        verify(orderPaymentEvents).codConfirmed(1, 6);
        verify(orderPaymentEvents, never()).paymentSucceeded(anyInt(), anyInt());
    }

    @Test
    void codCollected_marksTheCashPaymentSucceededOnce() {
        testPayment.setMethod(Payment.PaymentMethod.COD);
        testPayment.setStatus(Payment.PaymentStatus.PENDING);
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));
        when(paymentDao.save(any(Payment.class))).thenAnswer(i -> i.getArgument(0));

        paymentService.codCollected(1);
        paymentService.codCollected(1);

        assertEquals(Payment.PaymentStatus.SUCCESS, testPayment.getStatus());
        verify(paymentDao, times(1)).save(testPayment);
    }

    @Test
    void processPayment_shouldThrowWhenOrderNotFound() {
        when(orderLookup.requireOrder(999)).thenThrow(ResourceNotFoundException.of("Order", 999));

        assertThrows(ResourceNotFoundException.class, () ->
                paymentService.processPayment(999, Payment.PaymentMethod.COD, OWNER_ID, false));
    }

    @Test
    void processPayment_shouldThrowWhenOrderNotPayable() {
        when(orderLookup.requireOrder(1)).thenReturn(order("PAID"));

        assertThrows(BusinessRuleException.class, () ->
                paymentService.processPayment(1, Payment.PaymentMethod.CARD, OWNER_ID, false));

        verify(orderPaymentEvents, never()).paymentSucceeded(anyInt(), anyInt());
    }

    @Test
    void processPayment_shouldRejectPayingSomeoneElsesOrder() {
        when(orderLookup.requireOrder(1)).thenReturn(order("CREATED"));

        assertThrows(AccessDeniedException.class, () ->
                paymentService.processPayment(1, Payment.PaymentMethod.CARD, OTHER_USER_ID, false));

        verify(paymentDao, never()).save(any(Payment.class));
    }

    @Test
    void processPayment_shouldRejectDoublePayment() {
        when(orderLookup.requireOrder(1)).thenReturn(order("CREATED"));
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));

        assertThrows(BusinessRuleException.class, () ->
                paymentService.processPayment(1, Payment.PaymentMethod.CARD, OWNER_ID, false));
    }

    @Test
    void getPaymentByOrder_shouldReturnPaymentWhenExists() {
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));

        Payment result = paymentService.getPaymentByOrder(1, OWNER_ID, false);

        assertNotNull(result);
        assertEquals(1, result.getId());
    }

    @Test
    void getPaymentByOrder_shouldReturnNullWhenNotExists() {
        when(paymentDao.findByOrderId(999)).thenReturn(Optional.empty());

        Payment result = paymentService.getPaymentByOrder(999, OWNER_ID, false);

        assertNull(result);
    }

    @Test
    void getPaymentByOrder_shouldRejectOtherUsersPayment() {
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));

        assertThrows(AccessDeniedException.class, () ->
                paymentService.getPaymentByOrder(1, OTHER_USER_ID, false));
    }

    @Test
    void getPaymentByOrder_shouldAllowAdmin() {
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));

        assertNotNull(paymentService.getPaymentByOrder(1, OTHER_USER_ID, true));
    }

    @Test
    void refundPayment_shouldRefundAndRestoreStock() {
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));
        when(paymentDao.save(any(Payment.class))).thenAnswer(i -> i.getArgument(0));

        Payment result = paymentService.refundPayment(1);

        assertEquals(Payment.PaymentStatus.REFUNDED, result.getStatus());
        // Order marks itself REFUNDED, not CANCELLED - cancelling lost the fact that
        // money had been returned - and gives the stock back.
        verify(orderPaymentEvents).paymentRefunded(1, 1);
    }

    /**
     * Regression: refunds used to delegate to cancelOrder, which rejected SHIPPED
     * and DELIVERED orders outright, making the most common refund impossible.
     * Payment no longer looks at the order's status at all when refunding; that
     * Order accepts a refund of a delivered order is asserted in OrderServiceTest.
     */
    @Test
    void refundPayment_shouldRefundDeliveredOrder() {
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));
        when(paymentDao.save(any(Payment.class))).thenAnswer(i -> i.getArgument(0));

        Payment result = paymentService.refundPayment(1);

        assertEquals(Payment.PaymentStatus.REFUNDED, result.getStatus());
        verify(orderLookup, never()).requireOrder(anyInt());
        verify(orderPaymentEvents).paymentRefunded(1, 1);
    }

    /** Bug 3: an admin refund of a Razorpay payment marked it REFUNDED and returned no money. */
    @Test
    void refundPayment_shouldReturnTheMoneyThroughTheGatewayExactlyOnce() {
        testPayment.setRazorpayPaymentId("pay_1");
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));
        when(paymentDao.save(any(Payment.class))).thenAnswer(i -> i.getArgument(0));

        Payment result = paymentService.refundPayment(1);

        verify(gateway, times(1)).refund("pay_1");
        assertEquals(Payment.PaymentStatus.REFUNDED, result.getStatus());
        verify(orderPaymentEvents).paymentRefunded(1, 1);
    }

    @Test
    void refundPayment_shouldChangeNothingWhenTheGatewayFails() {
        testPayment.setRazorpayPaymentId("pay_1");
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));
        doThrow(new BusinessRuleException("Refund could not be processed by the gateway."))
                .when(gateway).refund("pay_1");

        assertThrows(BusinessRuleException.class, () -> paymentService.refundPayment(1));

        assertEquals(Payment.PaymentStatus.SUCCESS, testPayment.getStatus());
        verify(paymentDao, never()).save(any(Payment.class));
        verify(orderPaymentEvents, never()).paymentRefunded(anyInt(), anyInt());
    }

    @Test
    void refundPayment_ofCashOnDeliveryIsRecordedAsManual() {
        testPayment.setMethod(Payment.PaymentMethod.COD);
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));
        when(paymentDao.save(any(Payment.class))).thenAnswer(i -> i.getArgument(0));

        Payment result = paymentService.refundPayment(1);

        verify(gateway, never()).refund(anyString());
        assertEquals(Payment.PaymentStatus.REFUNDED, result.getStatus());
        assertTrue(result.getFailureReason().contains("manual"), result.getFailureReason());
    }

    @Test
    void refundPayment_shouldThrowWhenPaymentNotSuccessful() {
        testPayment.setStatus(Payment.PaymentStatus.FAILED);
        when(paymentDao.findByOrderId(1)).thenReturn(Optional.of(testPayment));

        assertThrows(BusinessRuleException.class, () -> paymentService.refundPayment(1));

        verify(orderPaymentEvents, never()).paymentRefunded(anyInt(), anyInt());
    }

    @Test
    void refundPayment_shouldThrowWhenPaymentMissing() {
        when(paymentDao.findByOrderId(42)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> paymentService.refundPayment(42));
    }
}

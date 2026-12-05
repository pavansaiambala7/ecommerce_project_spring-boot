package com.shopkart.payment.service;

import java.util.UUID;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.payment.client.OrderLookup;
import com.shopkart.payment.client.OrderLookup.OrderView;
import com.shopkart.payment.client.OrderPaymentEvents;
import com.shopkart.payment.dao.PaymentDao;
import com.shopkart.payment.model.Payment;
import com.shopkart.payment.razorpay.RazorpayGateway;

@Service
public class PaymentService {

    private final PaymentDao paymentDao;
    private final OrderLookup orderLookup;
    private final OrderPaymentEvents orderPaymentEvents;
    private final RazorpayGateway gateway;

    public PaymentService(PaymentDao paymentDao, OrderLookup orderLookup, OrderPaymentEvents orderPaymentEvents,
            RazorpayGateway gateway) {
        this.gateway = gateway;
        this.paymentDao = paymentDao;
        this.orderLookup = orderLookup;
        this.orderPaymentEvents = orderPaymentEvents;
    }

    @Transactional
    public Payment processPayment(int orderId, Payment.PaymentMethod method, int callerId, boolean callerIsAdmin) {
        OrderView order = orderLookup.requireOrder(orderId);
        assertVisible(order.customerId(), callerId, callerIsAdmin);

        if (!"CREATED".equals(order.status())) {
            throw new BusinessRuleException("Order is not in a payable state: " + order.status() + ".");
        }
        if (paymentDao.findByOrderId(orderId).isPresent()) {
            throw new BusinessRuleException("Order " + orderId + " has already been paid.");
        }

        Payment payment = new Payment();
        payment.setOrderId(orderId);
        payment.setCustomerId(order.customerId());
        payment.setAmount(order.totalAmount());
        payment.setMethod(method);
        payment.setTransactionId(UUID.randomUUID().toString());

        if (method == Payment.PaymentMethod.COD) {
            // Nothing has been paid yet: the cash changes hands at the door. The
            // monolith recorded SUCCESS here and the order became PAID with no
            // money taken. Now the payment waits as PENDING, and Order only
            // learns the order may ship; delivery tells Payment it was collected.
            payment.setStatus(Payment.PaymentStatus.PENDING);
            payment = paymentDao.save(payment);
            orderPaymentEvents.codConfirmed(orderId, payment.getId());
            return payment;
        }

        // A real gateway call belongs here. It would throw on failure, which rolls
        // the transaction back; the previous try/catch wrapped two setters that
        // could not throw and set a FAILED status the same transaction discarded.
        payment.setStatus(Payment.PaymentStatus.SUCCESS);
        payment = paymentDao.save(payment);

        orderPaymentEvents.paymentSucceeded(orderId, payment.getId());
        return payment;
    }

    @Transactional(readOnly = true)
    public Payment getPaymentByOrder(int orderId, int callerId, boolean callerIsAdmin) {
        Payment payment = paymentDao.findByOrderId(orderId).orElse(null);
        if (payment == null) {
            return null;
        }
        assertVisible(payment.getCustomerId(), callerId, callerIsAdmin);
        return payment;
    }

    /**
     * Refunds a successful payment and returns the stock.
     *
     * <p>This no longer delegates to {@code cancelOrder}, which refuses SHIPPED and
     * DELIVERED orders - precisely the ones that get refunded - and which overwrote
     * the outcome with CANCELLED, losing the fact that money was returned.
     */
    @Transactional
    public Payment refundPayment(int orderId) {
        Payment payment = paymentDao.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order: " + orderId));
        if (payment.getStatus() != Payment.PaymentStatus.SUCCESS) {
            throw new BusinessRuleException("Cannot refund a payment with status " + payment.getStatus() + ".");
        }

        if (payment.getRazorpayPaymentId() != null) {
            // The money goes back first. If the gateway refuses, it throws, and
            // nothing here has changed: the payment is still SUCCESS and Order
            // is told nothing. Marking it REFUNDED without this call - as the
            // monolith did - told the shop the money was returned when it was not.
            gateway.refund(payment.getRazorpayPaymentId());
        } else {
            // Cash on delivery (or a payment taken outside Razorpay): there is no
            // gateway to return it through, so someone hands it back.
            payment.setFailureReason("Refund to be made manually: not paid through Razorpay.");
        }
        payment.setStatus(Payment.PaymentStatus.REFUNDED);
        payment = paymentDao.save(payment);
        // Order returns the stock if the order still held it, and records REFUNDED.
        orderPaymentEvents.paymentRefunded(orderId, payment.getId());
        return payment;
    }

    /**
     * The courier collected the cash: Order says so when the order is DELIVERED.
     * Idempotent - Order's outbox may deliver this twice - and only a PENDING
     * cash payment changes.
     */
    @Transactional
    public void codCollected(int orderId) {
        Payment payment = paymentDao.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order: " + orderId));
        if (payment.getMethod() != Payment.PaymentMethod.COD || payment.getStatus() != Payment.PaymentStatus.PENDING) {
            return;
        }
        payment.setStatus(Payment.PaymentStatus.SUCCESS);
        paymentDao.save(payment);
    }

    private void assertVisible(int ownerId, int callerId, boolean callerIsAdmin) {
        if (!callerIsAdmin && ownerId != callerId) {
            throw new AccessDeniedException("You do not have access to this order.");
        }
    }
}

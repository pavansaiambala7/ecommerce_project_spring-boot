package com.shopkart.payment.razorpay;

import java.math.BigDecimal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

/**
 * Online payment through Razorpay.
 *
 * <p>Split into two steps because the customer pays in between them:
 * {@link #startPayment} creates a gateway order, the browser completes payment
 * in Razorpay's widget, then {@link #confirmPayment} verifies what the browser
 * reports.
 *
 * <p>The design rule throughout is that the browser is an untrusted witness. It
 * reports a payment id and a signature; only the signature, computed with a
 * secret the browser never sees, decides whether that report is believed. The
 * amount is likewise taken from our own order row, never from the request, so
 * a tampered client cannot pay ten rupees for a ten-thousand rupee basket.
 */
@Service
public class RazorpayPaymentService {

	private static final Logger log = LoggerFactory.getLogger(RazorpayPaymentService.class);

	private final PaymentDao paymentDao;
	private final OrderLookup orderLookup;
	private final OrderPaymentEvents orderPaymentEvents;
	private final RazorpayGateway gateway;

	public RazorpayPaymentService(PaymentDao paymentDao, OrderLookup orderLookup,
			OrderPaymentEvents orderPaymentEvents, RazorpayGateway gateway) {
		this.paymentDao = paymentDao;
		this.orderLookup = orderLookup;
		this.orderPaymentEvents = orderPaymentEvents;
		this.gateway = gateway;
	}

	/** What the browser needs to open Razorpay's checkout widget. */
	public record CheckoutSession(String razorpayOrderId, String keyId, long amountMinor,
			String currency, int orderId) {
	}

	@Transactional
	public CheckoutSession startPayment(int orderId, int callerId, boolean callerIsAdmin) {
		OrderView order = orderLookup.requireOrder(orderId);
		assertVisible(order.customerId(), callerId, callerIsAdmin);

		if (!"CREATED".equals(order.status())) {
			throw new BusinessRuleException("Order is not in a payable state: " + order.status() + ".");
		}

		Payment existing = paymentDao.findByOrderId(orderId).orElse(null);
		if (existing != null && existing.getStatus() == Payment.PaymentStatus.SUCCESS) {
			throw new BusinessRuleException("Order " + orderId + " has already been paid.");
		}

		// Reuse a pending attempt rather than creating a second gateway order.
		// A customer who closes the widget and comes back should resume, not
		// leave a trail of abandoned orders for reconciliation to puzzle over.
		if (existing != null && existing.getRazorpayOrderId() != null) {
			return new CheckoutSession(existing.getRazorpayOrderId(), gateway.getPublicKeyId(),
					gateway.toMinorUnits(existing.getAmount()), "INR", orderId);
		}

		// The amount comes from the order row. Accepting it from the request
		// would let anyone choose their own price.
		BigDecimal amount = order.totalAmount();
		String razorpayOrderId = gateway.createOrder(orderId, amount);

		Payment payment = existing != null ? existing : new Payment();
		payment.setOrderId(orderId);
		payment.setCustomerId(order.customerId());
		payment.setAmount(amount);
		payment.setMethod(Payment.PaymentMethod.CARD);
		payment.setStatus(Payment.PaymentStatus.PENDING);
		payment.setRazorpayOrderId(razorpayOrderId);
		payment.setTransactionId(razorpayOrderId);
		paymentDao.save(payment);

		log.info("Started Razorpay payment for order {} ({})", orderId, razorpayOrderId);
		return new CheckoutSession(razorpayOrderId, gateway.getPublicKeyId(),
				gateway.toMinorUnits(amount), "INR", orderId);
	}

	/**
	 * Confirms a payment the browser reports as complete.
	 *
	 * <p>Success here is decided by the signature, not by the browser saying so.
	 * A failed check is recorded rather than ignored: repeated invalid
	 * signatures on one order is what an attempt to forge a payment looks like.
	 */
	@Transactional
	public Payment confirmPayment(String razorpayOrderId, String razorpayPaymentId, String signature,
			int callerId, boolean callerIsAdmin) {
		Payment payment = paymentDao.findByRazorpayOrderId(razorpayOrderId)
				.orElseThrow(() -> new ResourceNotFoundException("Unknown payment: " + razorpayOrderId));
		assertVisible(payment.getCustomerId(), callerId, callerIsAdmin);

		// The webhook may have confirmed this already. Returning the settled
		// payment is correct; re-running would double-mark the order.
		if (payment.getStatus() == Payment.PaymentStatus.SUCCESS) {
			return payment;
		}

		if (!gateway.verifyPaymentSignature(razorpayOrderId, razorpayPaymentId, signature)) {
			payment.setStatus(Payment.PaymentStatus.FAILED);
			payment.setFailureReason("Signature verification failed");
			paymentDao.save(payment);
			log.warn("Signature verification FAILED for {} (order {})", razorpayOrderId, payment.getOrderId());
			throw new BusinessRuleException("Payment could not be verified.");
		}

		return settle(payment, razorpayPaymentId, signature);
	}

	/**
	 * Marks a payment successful. Shared by the browser callback and the
	 * webhook, which race each other - whichever arrives first wins, and the
	 * other finds the payment already settled.
	 *
	 * <p>The order's move to PAID is Order's decision, not this method's: it is
	 * reported, and Order refuses it if the order can no longer be paid - say it
	 * was cancelled while the customer was in Razorpay's widget. The monolith set
	 * PAID unconditionally here and so re-activated such orders.
	 */
	@Transactional
	public Payment settle(Payment payment, String razorpayPaymentId, String signature) {
		if (payment.getStatus() == Payment.PaymentStatus.SUCCESS) {
			return payment;
		}
		payment.setRazorpayPaymentId(razorpayPaymentId);
		payment.setRazorpaySignature(signature);
		payment.setTransactionId(razorpayPaymentId);
		payment.setStatus(Payment.PaymentStatus.SUCCESS);
		payment.setFailureReason(null);
		payment = paymentDao.save(payment);

		// Order hears of it through the outbox once this commits; a refusal comes
		// back to PaymentOutcomes, which logs it as this method used to.
		orderPaymentEvents.paymentSucceeded(payment.getOrderId(), payment.getId());
		log.info("Payment {} confirmed for order {}", razorpayPaymentId, payment.getOrderId());
		return payment;
	}

	/**
	 * Gives back a payment Order refused - the order was cancelled while the
	 * shopper was in Razorpay's checkout. Before this the refusal was only logged
	 * and the shop kept the money for an order it would never ship.
	 *
	 * <p>Called by the outbox relay when Order answers 409, inside the relay's
	 * transaction: if the gateway refund fails, the exception rolls that back and
	 * the message is delivered - and refused, and refunded - again. Only a
	 * payment still marked SUCCESS is touched, so a repeat does nothing.
	 */
	@Transactional
	public void returnRefusedPayment(int paymentId, String reason) {
		Payment payment = paymentDao.findById(paymentId).orElse(null);
		if (payment == null || payment.getStatus() != Payment.PaymentStatus.SUCCESS) {
			return;
		}
		if (payment.getRazorpayPaymentId() != null) {
			gateway.refund(payment.getRazorpayPaymentId());
			payment.setStatus(Payment.PaymentStatus.REFUNDED);
			payment.setFailureReason("Refunded: the order was no longer payable (" + reason + ")");
		} else {
			// Cash on delivery: nothing was collected, so there is nothing to return.
			payment.setStatus(Payment.PaymentStatus.FAILED);
			payment.setFailureReason("The order was no longer payable (" + reason + "); nothing was collected");
		}
		paymentDao.save(payment);
		log.warn("Payment {} for order {} returned: Order refused it ({})", paymentId, payment.getOrderId(), reason);
	}

	/**
	 * Order refused a cash-on-delivery confirmation: the order was cancelled
	 * first. No money was ever taken, so the payment simply fails.
	 */
	@Transactional
	public void cancelRefusedCashOnDelivery(int paymentId, String reason) {
		paymentDao.findById(paymentId)
				.filter(payment -> payment.getStatus() == Payment.PaymentStatus.PENDING)
				.ifPresent(payment -> {
					payment.setStatus(Payment.PaymentStatus.FAILED);
					payment.setFailureReason("The order was no longer open (" + reason + ")");
					paymentDao.save(payment);
				});
	}

	@Transactional
	public void markFailed(String razorpayOrderId, String reason) {
		paymentDao.findByRazorpayOrderId(razorpayOrderId).ifPresent(payment -> {
			if (payment.getStatus() != Payment.PaymentStatus.SUCCESS) {
				payment.setStatus(Payment.PaymentStatus.FAILED);
				payment.setFailureReason(reason);
				paymentDao.save(payment);
			}
		});
	}

	public boolean isConfigured() {
		return gateway.isConfigured();
	}

	private void assertVisible(int ownerId, int callerId, boolean callerIsAdmin) {
		if (!callerIsAdmin && ownerId != callerId) {
			throw new AccessDeniedException("You do not have access to this order.");
		}
	}
}

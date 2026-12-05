package com.shopkart.payment.client;

/**
 * Tells Order what happened to the money.
 *
 * <p>Delivered through the outbox: each call writes a message in the same
 * transaction as the payment change, and the relay posts it to Order's
 * {@code POST /internal/orders/{id}/payment-succeeded} or {@code payment-refunded}
 * afterwards. Both are keyed by payment id and safe to repeat, because a message
 * whose answer was lost is sent again.
 *
 * <p>Order's answer therefore arrives after the payment has committed. A refusal
 * - the order was cancelled while the customer was paying - comes back to
 * {@link PaymentOutcomes} rather than as a return value here.
 */
public interface OrderPaymentEvents {

	void paymentSucceeded(int orderId, int paymentId);

	void paymentRefunded(int orderId, int paymentId);

	/**
	 * The shopper chose cash on delivery: nothing is paid yet, but the order may
	 * be shipped. Order refuses it (409) if the order is no longer open.
	 */
	void codConfirmed(int orderId, int paymentId);
}

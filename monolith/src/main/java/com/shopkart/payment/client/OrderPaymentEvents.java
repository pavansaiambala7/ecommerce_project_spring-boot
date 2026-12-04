package com.shopkart.payment.client;

/**
 * Tells Order what happened to the money.
 *
 * <p>Shaped like Order's {@code POST /internal/orders/{id}/payment-succeeded}
 * and {@code payment-refunded}. Both are keyed by payment id and safe to repeat,
 * because once delivery goes through the outbox a message can arrive twice.
 */
public interface OrderPaymentEvents {

	/**
	 * @return true when the order is now PAID, including when it already was;
	 *         false when Order refused the move, for example because the order
	 *         was cancelled while the customer was paying. Refusal is a return
	 *         value rather than an exception so that the payment's own success,
	 *         recorded in the same transaction today, is not rolled back with it.
	 */
	boolean paymentSucceeded(int orderId, int paymentId);

	void paymentRefunded(int orderId, int paymentId);
}

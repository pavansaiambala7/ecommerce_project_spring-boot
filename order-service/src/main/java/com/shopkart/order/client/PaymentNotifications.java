package com.shopkart.order.client;

/**
 * What Order tells Payment. Delivered through the outbox, in the caller's
 * transaction: shaped like Payment's
 * {@code POST /internal/payments/by-order/{orderId}/cod-collected}.
 */
public interface PaymentNotifications {

	/** A cash-on-delivery order was delivered, so the courier collected the cash. */
	void codCollected(int orderId);
}

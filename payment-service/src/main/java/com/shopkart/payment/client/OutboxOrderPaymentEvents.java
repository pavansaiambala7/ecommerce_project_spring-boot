package com.shopkart.payment.client;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.shopkart.common.outbox.Outbox;

/** Payment → Order notifications, as outbox messages in the caller's transaction. */
@Component
class OutboxOrderPaymentEvents implements OrderPaymentEvents {

	static final String ORDER = "order";

	private final Outbox outbox;

	OutboxOrderPaymentEvents(Outbox outbox) {
		this.outbox = outbox;
	}

	@Override
	public void paymentSucceeded(int orderId, int paymentId) {
		outbox.send(ORDER, "/internal/orders/" + orderId + "/payment-succeeded", Map.of("paymentId", paymentId));
	}

	@Override
	public void codConfirmed(int orderId, int paymentId) {
		outbox.send(ORDER, "/internal/orders/" + orderId + "/cod-confirmed", Map.of("paymentId", paymentId));
	}

	@Override
	public void paymentRefunded(int orderId, int paymentId) {
		outbox.send(ORDER, "/internal/orders/" + orderId + "/payment-refunded", Map.of("paymentId", paymentId));
	}
}

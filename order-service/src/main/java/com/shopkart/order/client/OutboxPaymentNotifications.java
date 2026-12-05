package com.shopkart.order.client;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.shopkart.common.outbox.Outbox;

/** Order → Payment, as outbox messages in the caller's transaction. */
@Component
class OutboxPaymentNotifications implements PaymentNotifications {

	private final Outbox outbox;

	OutboxPaymentNotifications(Outbox outbox) {
		this.outbox = outbox;
	}

	@Override
	public void codCollected(int orderId) {
		outbox.send("payment", "/internal/payments/by-order/" + orderId + "/cod-collected", Map.of());
	}
}

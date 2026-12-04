package com.shopkart.monolith.wiring;

import org.springframework.stereotype.Component;

import com.shopkart.order.service.OrderService;
import com.shopkart.payment.client.OrderPaymentEvents;

/**
 * Payment → Order notifications, in process and therefore synchronous. When
 * Payment is extracted these become outbox rows delivered by the relay.
 */
@Component
class InProcessOrderPaymentEvents implements OrderPaymentEvents {

	private final OrderService orders;

	InProcessOrderPaymentEvents(OrderService orders) {
		this.orders = orders;
	}

	@Override
	public boolean paymentSucceeded(int orderId, int paymentId) {
		return orders.recordPaymentSucceeded(orderId, paymentId);
	}

	@Override
	public void paymentRefunded(int orderId, int paymentId) {
		orders.recordPaymentRefunded(orderId, paymentId);
	}
}

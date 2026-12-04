package com.shopkart.monolith.wiring;

import org.springframework.stereotype.Component;

import com.shopkart.order.service.OrderService;
import com.shopkart.order.service.OrderService.OrderSummary;
import com.shopkart.payment.client.OrderLookup;

/** Payment → Order reads, in process. Replaced when Payment is extracted. */
@Component
class InProcessPaymentOrderLookup implements OrderLookup {

	private final OrderService orders;

	InProcessPaymentOrderLookup(OrderService orders) {
		this.orders = orders;
	}

	@Override
	public OrderView requireOrder(int orderId) {
		OrderSummary order = orders.summary(orderId);
		return new OrderView(order.id(), order.customerId(), order.status(), order.totalAmount(),
				order.itemCount());
	}
}

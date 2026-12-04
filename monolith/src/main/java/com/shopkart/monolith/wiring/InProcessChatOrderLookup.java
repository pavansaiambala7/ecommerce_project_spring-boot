package com.shopkart.monolith.wiring;

import java.util.Optional;

import org.springframework.stereotype.Component;

import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.order.service.OrderService;
import com.shopkart.order.service.OrderService.OrderSummary;
import com.shopkart.product.client.OrderLookup;

/** Product's assistant → Order reads, in process. Replaced when Product is extracted. */
@Component
class InProcessChatOrderLookup implements OrderLookup {

	private final OrderService orders;

	InProcessChatOrderLookup(OrderService orders) {
		this.orders = orders;
	}

	@Override
	public Optional<OrderView> findOrder(int orderId) {
		try {
			OrderSummary order = orders.summary(orderId);
			return Optional.of(new OrderView(order.id(), order.customerId(), order.status(),
					order.totalAmount(), order.itemCount()));
		} catch (ResourceNotFoundException e) {
			return Optional.empty();
		}
	}
}

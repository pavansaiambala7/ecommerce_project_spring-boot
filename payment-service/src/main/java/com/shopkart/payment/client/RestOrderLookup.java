package com.shopkart.payment.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceRestClients;

/**
 * Payment → Order over HTTP, as this service: an order's owner, status and
 * total before money is taken for it. A read, so retried on outages; an unknown
 * order comes back as the same 404 the in-process call raised.
 */
@Component
class RestOrderLookup implements OrderLookup {

	private static final String PROVIDER = "order";

	private final OrderServiceApi api;
	private final RemoteCalls calls;

	RestOrderLookup(ServiceRestClients clients, RemoteCalls calls,
			@Value("${shopkart.outbox.destinations.order}") String orderServiceUri) {
		this.api = clients.serviceApi(orderServiceUri, OrderServiceApi.class);
		this.calls = calls;
	}

	@Override
	public OrderView requireOrder(int orderId) {
		OrderServiceApi.InternalOrder order = calls.retryable(PROVIDER, () -> api.order(orderId).getData());
		return new OrderView(order.id(), order.customerId(), order.status(), order.totalAmount(), order.itemCount());
	}
}

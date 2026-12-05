package com.shopkart.product.client;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceRestClients;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.exception.ServiceUnavailableException;

/**
 * Product's assistant → Order over HTTP, as the shopper: the call carries the
 * shopper's own token, so Order shows them only their own orders whatever
 * number they typed. The assistant keeps its own ownership check as well.
 *
 * <p>An order Order will not show - missing, someone else's - is simply absent.
 * Order being down is absent too: the assistant then answers without order
 * details rather than failing the whole chat turn.
 */
@Component
class RestOrderLookup implements OrderLookup {

	private static final String PROVIDER = "order";

	private final OrderServiceApi api;
	private final RemoteCalls calls;

	RestOrderLookup(RestClient.Builder builder, RemoteCalls calls,
			@Value("${shopkart.services.order-uri}") String orderServiceUri) {
		this.api = ServiceRestClients.onBehalfOfCallerApi(builder, orderServiceUri, OrderServiceApi.class);
		this.calls = calls;
	}

	@Override
	public Optional<OrderView> findOrder(int orderId) {
		try {
			OrderServiceApi.InternalOrder order = calls.retryable(PROVIDER, () -> api.order(orderId).getData());
			return Optional.of(new OrderView(order.id(), order.customerId(), order.status(), order.totalAmount(),
					order.itemCount()));
		} catch (ResourceNotFoundException | ServiceUnavailableException
				| org.springframework.security.access.AccessDeniedException e) {
			return Optional.empty();
		}
	}
}

package com.shopkart.order.client;

import java.util.Collection;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceRestClients;

/**
 * Order → Product over HTTP: live product details for the cart, and the stock
 * an order takes and gives back.
 *
 * <p>Every call here may be retried. Reads trivially; reserve and release
 * because Product keys both by the order id, so a repeat answers with the first
 * result rather than taking or returning stock twice. A short-stock refusal
 * (409) and an unknown product (404) are answers, never retried, and come back
 * as the same exceptions the in-process calls threw.
 */
@Component
class RestProductCatalog implements ProductCatalog, StockReservations {

	private static final String PROVIDER = "product";

	private final ProductServiceApi api;
	private final RemoteCalls calls;

	RestProductCatalog(ServiceRestClients clients, RemoteCalls calls,
			@Value("${shopkart.services.product-uri}") String productServiceUri) {
		this.api = clients.serviceApi(productServiceUri, ProductServiceApi.class);
		this.calls = calls;
	}

	@Override
	public List<ProductSummary> findProducts(Collection<Integer> productIds) {
		if (productIds.isEmpty()) {
			return List.of();
		}
		return calls.retryable(PROVIDER, () -> api.findProducts(productIds).getData()).stream()
				.map(product -> new ProductSummary(product.id(), product.name(), product.price(), product.mrp(),
						product.imageUrl(), product.quantity()))
				.toList();
	}

	@Override
	public List<ReservedLine> reserve(int reservationId, List<Line> lines) {
		ProductServiceApi.ReservationRequest request = new ProductServiceApi.ReservationRequest(reservationId,
				lines.stream().map(line -> new ProductServiceApi.ReservationLine(line.productId(), line.quantity()))
						.toList());
		return calls.retryable(PROVIDER, () -> api.reserve(request).getData()).stream()
				.map(line -> new ReservedLine(line.productId(), line.quantity(), line.unitPrice(), line.name(),
						line.imageUrl()))
				.toList();
	}

	@Override
	public void release(int reservationId) {
		calls.retryable(PROVIDER, () -> api.release(reservationId));
	}
}

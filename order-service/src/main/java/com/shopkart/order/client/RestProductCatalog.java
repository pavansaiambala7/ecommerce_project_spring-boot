package com.shopkart.order.client;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceRestClients;
import com.shopkart.common.outbox.Outbox;

/**
 * Order → Product over HTTP: live product details for the cart, and the stock
 * an order takes and gives back.
 *
 * <p>Reads and reservations are made directly and may be retried: reads
 * trivially, reservations because Product keys them by the order id, so a repeat
 * answers with the first result rather than taking stock twice. A short-stock
 * refusal (409) and an unknown product (404) are answers, never retried, and come
 * back as the same exceptions the in-process calls threw. Releases go through the
 * outbox instead.
 */
@Component
class RestProductCatalog implements ProductCatalog, StockReservations {

	private static final String PROVIDER = "product";

	private final ProductServiceApi api;
	private final RemoteCalls calls;
	private final Outbox outbox;

	RestProductCatalog(ServiceRestClients clients, RemoteCalls calls, Outbox outbox,
			@Value("${shopkart.services.product-uri}") String productServiceUri) {
		this.api = clients.serviceApi(productServiceUri, ProductServiceApi.class);
		this.calls = calls;
		this.outbox = outbox;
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

	/**
	 * Through the outbox, in the caller's transaction: the order's new status and
	 * the instruction to return its stock commit together, and the relay delivers
	 * the instruction however long Product takes to come back. A cancellation
	 * therefore never fails, nor keeps the units, because Product was down.
	 */
	@Override
	public void release(int reservationId) {
		outbox.send(PROVIDER, "/internal/reservations/" + reservationId + "/release", Map.of());
	}
}

package com.shopkart.order.support;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.exception.ServiceUnavailableException;
import com.shopkart.order.client.ProductCatalog;
import com.shopkart.order.client.StockReservations;

/**
 * Product, as Order's integration tests see it now that the catalogue
 * lives in another service: a small shelf of products and the same reservation
 * rules Product applies - all lines or none, keyed by the order id, a repeat
 * answered with the first result, release idempotent.
 *
 * <p>Picked up by component scanning from the test classpath and marked
 * primary, like StubUserDirectory. Product's real reservations, under real
 * concurrency, are tested in product-service; the REST client against a stubbed
 * HTTP server in RestProductCatalogTest.
 */
@Component
@Primary
public class StubCatalogue implements ProductCatalog, StockReservations {

	public static final int APPLES = 3;
	public static final int MANGOES = 6;
	public static final int TOMATOES = 15;

	private record Shelf(String name, BigDecimal price, BigDecimal mrp, String imageUrl) {
	}

	private record Held(boolean released, List<ReservedLine> lines) {
	}

	private final Map<Integer, Shelf> shelf = Map.of(
			APPLES, new Shelf("Fresh Red Apples (1kg)", new BigDecimal("180.00"), null, "apples.webp"),
			MANGOES, new Shelf("Alphonso Mangoes (1kg)", new BigDecimal("650.00"), null, "mangoes.webp"),
			TOMATOES, new Shelf("Fresh Tomatoes (1kg)", new BigDecimal("40.00"), null, "tomatoes.webp"));
	private final Map<Integer, Integer> stock = new HashMap<>();
	private boolean down;
	private final Map<Integer, Held> reservations = new HashMap<>();

	public StubCatalogue() {
		reset();
	}

	/** Puts every product back to a generous stock and forgets all reservations. */
	public synchronized void reset() {
		shelf.keySet().forEach(id -> stock.put(id, 100));
		reservations.clear();
		down = false;
	}

	/** Product unreachable: every reservation fails as the REST client would report it. */
	public synchronized void goDown() {
		down = true;
	}

	public synchronized void setStock(int productId, int quantity) {
		stock.put(productId, quantity);
	}

	public synchronized int stock(int productId) {
		return stock.get(productId);
	}

	@Override
	public synchronized List<ProductSummary> findProducts(Collection<Integer> productIds) {
		return productIds.stream().distinct().filter(shelf::containsKey)
				.map(id -> {
					Shelf product = shelf.get(id);
					return new ProductSummary(id, product.name(), product.price(), product.mrp(), product.imageUrl(),
							stock.get(id));
				})
				.toList();
	}

	@Override
	public synchronized List<ReservedLine> reserve(int reservationId, List<Line> lines) {
		if (down) {
			throw new ServiceUnavailableException("The product service is unavailable. Try again shortly.");
		}
		Held existing = reservations.get(reservationId);
		if (existing != null) {
			if (existing.released()) {
				throw new BusinessRuleException("Reservation " + reservationId + " was already released.");
			}
			return existing.lines();
		}
		for (Line line : lines) {
			if (!shelf.containsKey(line.productId())) {
				throw ResourceNotFoundException.of("Product", line.productId());
			}
			if (stock.get(line.productId()) < line.quantity()) {
				throw new BusinessRuleException("Only " + stock.get(line.productId()) + " left of "
						+ shelf.get(line.productId()).name() + ".");
			}
		}
		List<ReservedLine> taken = new ArrayList<>();
		for (Line line : lines) {
			stock.merge(line.productId(), -line.quantity(), Integer::sum);
			Shelf product = shelf.get(line.productId());
			taken.add(new ReservedLine(line.productId(), line.quantity(), product.price(), product.name(),
					product.imageUrl()));
		}
		reservations.put(reservationId, new Held(false, List.copyOf(taken)));
		return List.copyOf(taken);
	}

	@Override
	public synchronized void release(int reservationId) {
		Held held = reservations.get(reservationId);
		if (held == null || held.released()) {
			return;
		}
		held.lines().forEach(line -> stock.merge(line.productId(), line.quantity(), Integer::sum));
		reservations.put(reservationId, new Held(true, held.lines()));
	}
}

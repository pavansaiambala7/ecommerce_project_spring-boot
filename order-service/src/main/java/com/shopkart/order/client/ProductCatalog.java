package com.shopkart.order.client;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

/**
 * Live product details for the cart: current name, price, photo and stock.
 *
 * <p>Shaped like Product's {@code GET /internal/products?ids=}. A cart shows
 * today's price, so these are read fresh each time; an order instead keeps the
 * snapshot taken when its stock was reserved.
 */
public interface ProductCatalog {

	/** Products by id. Ids that do not exist are simply absent from the result. */
	List<ProductSummary> findProducts(Collection<Integer> productIds);

	record ProductSummary(int id, String name, BigDecimal price, BigDecimal mrp, String imageUrl, int quantity) {
	}
}

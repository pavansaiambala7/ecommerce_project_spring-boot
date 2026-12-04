package com.shopkart.product.client;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Lets the shopping assistant answer "where is my order?".
 *
 * <p>Shaped like Order's {@code GET /internal/orders/{id}}. Once that is a REST
 * call it carries the caller's own token, so Order applies its ownership check;
 * the assistant also keeps its own, since the order number comes from whatever
 * the user typed.
 */
public interface OrderLookup {

	Optional<OrderView> findOrder(int orderId);

	record OrderView(int id, int customerId, String status, BigDecimal totalAmount, int itemCount) {
	}
}

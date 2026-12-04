package com.shopkart.payment.client;

import java.math.BigDecimal;

/**
 * What Payment needs to know about an order before taking money for it: who
 * owns it, whether it is payable, and how much it costs. The amount is always
 * read from here and never from the browser.
 *
 * <p>Shaped like Order's {@code GET /internal/orders/{id}}.
 */
public interface OrderLookup {

	/** @throws com.shopkart.common.exception.ResourceNotFoundException */
	OrderView requireOrder(int orderId);

	/** Status is a plain string: Payment must not depend on Order's enum. */
	record OrderView(int id, int customerId, String status, BigDecimal totalAmount, int itemCount) {
	}
}

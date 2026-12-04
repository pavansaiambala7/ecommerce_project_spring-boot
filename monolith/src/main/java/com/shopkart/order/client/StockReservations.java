package com.shopkart.order.client;

import java.math.BigDecimal;
import java.util.List;

/**
 * Takes and returns stock on Order's behalf.
 *
 * <p>Order no longer has product rows to lock, so the check-and-decrement that
 * used to happen under its own row lock is now Product's job, keyed by the order
 * id. Shaped like {@code POST /internal/reservations} and its release.
 */
public interface StockReservations {

	/**
	 * Takes stock for every line or for none of them, and returns each line's unit
	 * price, name and photo as they were at that moment, in the order requested.
	 * Repeating a call with the same id returns the first result instead of
	 * taking the stock twice.
	 *
	 * @throws com.shopkart.common.exception.ResourceNotFoundException for an
	 *         unknown product
	 * @throws com.shopkart.common.exception.BusinessRuleException when any line
	 *         is short; nothing is taken
	 */
	List<ReservedLine> reserve(int reservationId, List<Line> lines);

	/** Returns the stock. Does nothing if already released or never reserved. */
	void release(int reservationId);

	record Line(int productId, int quantity) {
	}

	record ReservedLine(int productId, int quantity, BigDecimal unitPrice, String name, String imageUrl) {
	}
}

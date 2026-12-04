package com.shopkart.monolith.wiring;

import java.util.List;

import org.springframework.stereotype.Component;

import com.shopkart.order.client.StockReservations;
import com.shopkart.product.stock.StockReservationService;

/** Order → Product stock, in process. Replaced when Product is extracted. */
@Component
class InProcessStockReservations implements StockReservations {

	private final StockReservationService reservations;

	InProcessStockReservations(StockReservationService reservations) {
		this.reservations = reservations;
	}

	@Override
	public List<ReservedLine> reserve(int reservationId, List<Line> lines) {
		return reservations.reserve(reservationId, lines.stream()
				.map(line -> new StockReservationService.Line(line.productId(), line.quantity()))
				.toList())
				.stream()
				.map(line -> new ReservedLine(line.productId(), line.quantity(), line.unitPrice(), line.name(),
						line.imageUrl()))
				.toList();
	}

	@Override
	public void release(int reservationId) {
		reservations.release(reservationId);
	}
}

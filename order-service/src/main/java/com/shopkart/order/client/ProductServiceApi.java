package com.shopkart.order.client;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import com.shopkart.common.api.ApiResponse;

/** Product's internal API, as Order calls it. Order's own copy of the shapes. */
@HttpExchange("/internal")
public interface ProductServiceApi {

	@GetExchange("/products")
	ApiResponse<List<InternalProduct>> findProducts(@RequestParam("ids") Collection<Integer> ids);

	@PostExchange("/reservations")
	ApiResponse<List<InternalReservedLine>> reserve(@RequestBody ReservationRequest request);

	@PostExchange("/reservations/{reservationId}/release")
	ApiResponse<Void> release(@PathVariable("reservationId") int reservationId);

	record InternalProduct(int id, String name, BigDecimal price, BigDecimal mrp, String imageUrl, int quantity) {
	}

	record ReservationRequest(int reservationId, List<ReservationLine> lines) {
	}

	record ReservationLine(int productId, int quantity) {
	}

	record InternalReservedLine(int productId, int quantity, BigDecimal unitPrice, String name, String imageUrl) {
	}
}

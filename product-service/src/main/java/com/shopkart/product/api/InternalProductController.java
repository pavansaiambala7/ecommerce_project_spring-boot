package com.shopkart.product.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.product.service.productService;
import com.shopkart.product.stock.StockReservationService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * What other services may ask of the catalogue: live product details for a cart,
 * and stock taken and given back for an order. Service tokens only; see
 * SecurityConfiguration.
 */
@RestController
@RequestMapping("/internal")
public class InternalProductController {

	/** Caps a single lookup, so one call cannot ask for the whole catalogue. */
	static final int MAX_IDS = 500;

	public record InternalProduct(int id, String name, BigDecimal price, BigDecimal mrp, String imageUrl,
			int quantity) {
	}

	public record ReservationLine(@Positive int productId, @Min(1) int quantity) {
	}

	public record ReservationRequest(@Positive int reservationId, @NotNull @NotEmpty List<@Valid ReservationLine> lines) {
	}

	private final productService products;
	private final StockReservationService reservations;

	public InternalProductController(productService products, StockReservationService reservations) {
		this.products = products;
		this.reservations = reservations;
	}

	/** Products by id. Ids that do not exist are simply absent from the result. */
	@GetMapping("/products")
	public ResponseEntity<ApiResponse<List<InternalProduct>>> findProducts(@RequestParam Set<Integer> ids) {
		if (ids.size() > MAX_IDS) {
			throw new IllegalArgumentException("At most " + MAX_IDS + " ids per request.");
		}
		List<InternalProduct> found = products.findByIds(ids).stream()
				.map(product -> new InternalProduct(product.getId(), product.getName(), product.getPrice(),
						product.getMrp(), product.getImage(),
						product.getQuantity()))
				.toList();
		return ResponseEntity.ok(ApiResponse.success(found));
	}

	/**
	 * Takes stock for every line or none: 404 for an unknown product, 409 when any
	 * line is short. Keyed by the reservation id, which is the order id, so a
	 * retried call answers with the first result instead of taking the stock
	 * twice - which is what makes it safe for Order to retry.
	 */
	@PostMapping("/reservations")
	public ResponseEntity<ApiResponse<List<StockReservationService.ReservedLine>>> reserve(
			@Valid @RequestBody ReservationRequest request) {
		List<StockReservationService.ReservedLine> reserved = reservations.reserve(request.reservationId(),
				request.lines().stream()
						.map(line -> new StockReservationService.Line(line.productId(), line.quantity()))
						.toList());
		return ResponseEntity.ok(ApiResponse.success(reserved));
	}

	/** Gives the stock back. Does nothing if already released or never reserved. */
	@PostMapping("/reservations/{reservationId}/release")
	public ResponseEntity<ApiResponse<Void>> release(@PathVariable int reservationId) {
		reservations.release(reservationId);
		return ResponseEntity.ok(ApiResponse.success("Reservation released", null));
	}
}

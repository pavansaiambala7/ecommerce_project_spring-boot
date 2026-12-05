package com.shopkart.order.api;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.api.ApiResponse;
import com.shopkart.common.security.CurrentUser;
import com.shopkart.common.security.ServicePrincipal;
import com.shopkart.order.service.OrderService;
import com.shopkart.order.service.OrderService.OrderSummary;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

/**
 * Order's internal API: an order's headline facts for other services, and the
 * payment events Payment's outbox delivers.
 *
 * <p>Unlike every other internal endpoint this one also accepts a shopper's own
 * token, because Product's assistant asks on the shopper's behalf
 * (docs/migration/MIGRATION_NOTES.md, note 4). A service token sees any order;
 * a shopper sees only their own, and someone else's order is "not found" rather than "forbidden", so
 * guessing numbers reveals nothing about which ones exist.
 */
@RestController
@RequestMapping("/internal/orders")
public class InternalOrderController {

	private final OrderService orderService;

	public InternalOrderController(OrderService orderService) {
		this.orderService = orderService;
	}

	@GetMapping("/{orderId}")
	public ResponseEntity<ApiResponse<OrderSummary>> order(@PathVariable int orderId, Authentication caller) {
		OrderSummary order = orderService.summary(orderId);
		boolean service = caller.getPrincipal() instanceof ServicePrincipal;
		boolean owner = caller.getPrincipal() instanceof CurrentUser user && user.getId() == order.customerId();
		if (!service && !owner) {
			throw ResourceNotFoundException.of("Order", orderId);
		}
		return ResponseEntity.ok(ApiResponse.success(order));
	}

	public record PaymentEvent(@Positive int paymentId) {
	}

	/**
	 * Payment's outbox, telling Order a payment succeeded. Keyed by payment id: a
	 * repeat for an order already PAID is a no-op. An order that can no longer be
	 * paid - cancelled while the shopper was paying - is a 409, an answer the relay
	 * does not retry but reports back to Payment.
	 */
	@PostMapping("/{orderId}/payment-succeeded")
	public ResponseEntity<ApiResponse<Void>> paymentSucceeded(@PathVariable int orderId,
			@Valid @RequestBody PaymentEvent event) {
		if (!orderService.recordPaymentSucceeded(orderId, event.paymentId())) {
			throw new BusinessRuleException("Order " + orderId + " can no longer be paid.");
		}
		return ResponseEntity.ok(ApiResponse.success("Payment recorded", null));
	}

	/** Payment's outbox: the shopper chose cash on delivery. 409 if the order is no longer open. */
	@PostMapping("/{orderId}/cod-confirmed")
	public ResponseEntity<ApiResponse<Void>> codConfirmed(@PathVariable int orderId,
			@Valid @RequestBody PaymentEvent event) {
		orderService.recordCodConfirmed(orderId, event.paymentId());
		return ResponseEntity.ok(ApiResponse.success("Cash on delivery confirmed", null));
	}

	/** Payment's outbox, telling Order money was returned. Idempotent, as before. */
	@PostMapping("/{orderId}/payment-refunded")
	public ResponseEntity<ApiResponse<Void>> paymentRefunded(@PathVariable int orderId,
			@Valid @RequestBody PaymentEvent event) {
		orderService.recordPaymentRefunded(orderId, event.paymentId());
		return ResponseEntity.ok(ApiResponse.success("Refund recorded", null));
	}
}

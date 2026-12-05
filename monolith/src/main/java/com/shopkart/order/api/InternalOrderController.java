package com.shopkart.order.api;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.api.ApiResponse;
import com.shopkart.common.security.CurrentUser;
import com.shopkart.common.security.ServicePrincipal;
import com.shopkart.order.service.OrderService;
import com.shopkart.order.service.OrderService.OrderSummary;

/**
 * An order's headline facts for other services.
 *
 * <p>Unlike every other internal endpoint this one also accepts a shopper's own
 * token, because Product's assistant asks on the shopper's behalf
 * (MIGRATION_NOTES 4). A service token sees any order; a shopper sees only their
 * own, and someone else's order is "not found" rather than "forbidden", so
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
}

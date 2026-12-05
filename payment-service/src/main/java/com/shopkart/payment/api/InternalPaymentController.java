package com.shopkart.payment.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.payment.service.PaymentService;

/** What Order tells Payment. Service tokens only; see SecurityConfiguration. */
@RestController
@RequestMapping("/internal/payments")
public class InternalPaymentController {

	private final PaymentService paymentService;

	public InternalPaymentController(PaymentService paymentService) {
		this.paymentService = paymentService;
	}

	/** A cash-on-delivery order was delivered, so the cash was collected. Safe to repeat. */
	@PostMapping("/by-order/{orderId}/cod-collected")
	public ResponseEntity<ApiResponse<Void>> codCollected(@PathVariable int orderId) {
		paymentService.codCollected(orderId);
		return ResponseEntity.ok(ApiResponse.success("Cash collected", null));
	}
}

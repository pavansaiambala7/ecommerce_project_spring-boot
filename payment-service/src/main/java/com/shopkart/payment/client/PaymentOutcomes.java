package com.shopkart.payment.client;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.common.outbox.OutboxOutcomeListener;
import com.shopkart.payment.razorpay.RazorpayPaymentService;

/**
 * Hears when Order refuses a payment notification: the order was cancelled
 * while the shopper was paying, so the payment must be given back. In the
 * monolith this refusal was only logged, and the shop kept the money.
 */
@Component
public class PaymentOutcomes implements OutboxOutcomeListener {

	private record PaymentEvent(int paymentId) {
	}

	private final RazorpayPaymentService payments;
	private final ObjectMapper objectMapper;

	public PaymentOutcomes(RazorpayPaymentService payments, ObjectMapper objectMapper) {
		this.payments = payments;
		this.objectMapper = objectMapper;
	}

	@Override
	public void refused(String destination, String path, String body, String reason) {
		try {
			int paymentId = objectMapper.readValue(body, PaymentEvent.class).paymentId();
			if (path.endsWith("/payment-succeeded")) {
				payments.returnRefusedPayment(paymentId, reason);
			} else if (path.endsWith("/cod-confirmed")) {
				payments.cancelRefusedCashOnDelivery(paymentId, reason);
			}
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("Unreadable payment-succeeded message: " + body, e);
		}
	}
}

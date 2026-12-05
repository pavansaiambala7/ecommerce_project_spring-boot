package com.shopkart.payment.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.shopkart.common.outbox.OutboxOutcomeListener;

/**
 * Hears when Order refuses a payment notification. In the monolith this was the
 * {@code false} that {@code recordPaymentSucceeded} returned to {@code settle()},
 * which logged it and did nothing more; that behaviour is kept as it was. The
 * money is not yet returned (Part B, bug 1).
 */
@Component
public class PaymentOutcomes implements OutboxOutcomeListener {

	private static final Logger log = LoggerFactory.getLogger(PaymentOutcomes.class);

	@Override
	public void refused(String destination, String path, String body, String reason) {
		if (path.endsWith("/payment-succeeded")) {
			log.warn("Payment captured but Order refused it ({} {}): {}; the money needs returning", path, body,
					reason);
		}
	}
}

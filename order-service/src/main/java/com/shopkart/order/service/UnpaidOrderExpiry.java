package com.shopkart.order.service;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every minute, cancels orders left unpaid for longer than
 * {@code app.orders.unpaid-expiry} (30 minutes by default) and returns their
 * stock. Razorpay's checkout lets a shopper retry a failed payment inside the
 * same session, so the window is generous and a failed attempt alone does not
 * close the order.
 */
@Component
public class UnpaidOrderExpiry {

	private static final Logger log = LoggerFactory.getLogger(UnpaidOrderExpiry.class);

	private final OrderService orderService;
	private final Duration expiry;

	public UnpaidOrderExpiry(OrderService orderService,
			@Value("${app.orders.unpaid-expiry:30m}") Duration expiry) {
		this.orderService = orderService;
		this.expiry = expiry;
	}

	@Scheduled(fixedDelayString = "${app.orders.sweep-ms:60000}", initialDelayString = "${app.orders.sweep-ms:60000}")
	public void expire() {
		int expired = orderService.expireUnpaidOrders(expiry);
		if (expired > 0) {
			log.info("Cancelled {} order(s) unpaid for over {}; their stock is going back", expired, expiry);
		}
	}
}

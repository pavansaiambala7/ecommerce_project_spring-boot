package com.shopkart.order.service;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every minute, cancels orders stuck in RESERVING for more than two minutes:
 * checkouts that saved their order but never heard back from Product, because
 * Product was down or this service restarted mid-checkout. Their stock, if any
 * was taken, goes back through the outbox.
 */
@Component
public class ReservationSweeper {

	private static final Logger log = LoggerFactory.getLogger(ReservationSweeper.class);

	private final OrderService orderService;
	private final Duration timeout;

	public ReservationSweeper(OrderService orderService,
			@Value("${app.orders.reserving-timeout-minutes:2}") long timeoutMinutes) {
		this.orderService = orderService;
		this.timeout = Duration.ofMinutes(timeoutMinutes);
	}

	@Scheduled(fixedDelayString = "${app.orders.sweep-ms:60000}", initialDelayString = "${app.orders.sweep-ms:60000}")
	public void sweep() {
		int cancelled = orderService.cancelStalledReservations(timeout);
		if (cancelled > 0) {
			log.warn("Cancelled {} order(s) stuck in RESERVING for over {}; their stock is being released",
					cancelled, timeout);
		}
	}
}

package com.shopkart.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.OrderItem;
import com.shopkart.order.support.StubCatalogue;
import com.shopkart.order.support.StubUserDirectory;
import com.shopkart.support.PostgresTestBase;

/**
 * Bug 5: cash on delivery was marked paid at checkout, so a COD order became
 * PAID with no money taken. Now Payment tells Order only that the order is
 * COD-confirmed; the order may ship unpaid because of it, and delivery is what
 * tells Payment the cash was collected.
 */
@SpringBootTest
@ActiveProfiles("test")
class CashOnDeliveryTest extends PostgresTestBase {

	private final OrderService orderService;
	private final StubCatalogue catalogue;
	private final JdbcTemplate jdbc;

	CashOnDeliveryTest(OrderService orderService, StubCatalogue catalogue, JdbcTemplate jdbc) {
		this.orderService = orderService;
		this.catalogue = catalogue;
		this.jdbc = jdbc;
	}

	private Order order;

	@BeforeEach
	void placeAnOrder() {
		catalogue.reset();
		jdbc.update("DELETE FROM outbox");
		order = orderService.createOrder(StubUserDirectory.LISA, List.of(new OrderItem(StubCatalogue.APPLES, 1)));
	}

	private List<String> statusesSeen = new ArrayList<>();

	private void move(Order.OrderStatus status) {
		statusesSeen.add(orderService.updateOrderStatus(order.getId(), status).getStatus().name());
	}

	private List<String> messagesToPayment() {
		return jdbc.queryForList("SELECT path FROM outbox WHERE destination = 'payment' ORDER BY id", String.class);
	}

	@Test
	void theWholeCashOnDeliveryLifecycleEndsWithTheCashCollectedAndNeverPassesThroughPaid() {
		orderService.recordCodConfirmed(order.getId(), 31);
		orderService.recordCodConfirmed(order.getId(), 31); // a repeat is harmless

		assertEquals("CREATED", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class,
				order.getId()));
		move(Order.OrderStatus.SHIPPED);
		assertEquals(List.of(), messagesToPayment(), "nothing is collected before delivery");
		move(Order.OrderStatus.DELIVERED);

		assertEquals(List.of("SHIPPED", "DELIVERED"), statusesSeen);
		assertFalse(statusesSeen.contains("PAID"));
		assertEquals(List.of("/internal/payments/by-order/" + order.getId() + "/cod-collected"), messagesToPayment());
	}

	@Test
	void anOrderNobodyPaidOrConfirmedCannotShip() {
		assertThrows(BusinessRuleException.class, () -> move(Order.OrderStatus.SHIPPED));
	}

	/** The test bug 2 deferred to here: a COD-confirmed order is waiting for its courier, not abandoned. */
	@Test
	void aCodConfirmedOrderIsNotExpired() {
		orderService.recordCodConfirmed(order.getId(), 32);
		jdbc.update("UPDATE orders SET created_at = created_at - interval '2 hours' WHERE id = ?", order.getId());

		orderService.expireUnpaidOrders(Duration.ofMinutes(30));

		assertEquals("CREATED", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class,
				order.getId()));
	}

	@Test
	void aCancelledOrderRefusesCashOnDelivery() {
		orderService.cancelOrder(order.getId());

		assertThrows(BusinessRuleException.class, () -> orderService.recordCodConfirmed(order.getId(), 33));
	}
}

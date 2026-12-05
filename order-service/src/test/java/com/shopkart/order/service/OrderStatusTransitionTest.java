package com.shopkart.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.shopkart.order.client.StockReservations;
import com.shopkart.order.client.UserDirectory;
import com.shopkart.order.dao.OrderDao;
import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.Order.OrderStatus;
import com.shopkart.order.model.OrderItem;
import com.shopkart.support.ImmediateTransactions;

/**
 * An order's status decides whether stock is held and whether money is owed,
 * so it is not a field an admin endpoint should set to anything.
 *
 * <p>These exist because {@code isTerminal()} and {@code holdsStock()} were
 * written on the enum and then called from nowhere: the rules were documented
 * in code that never ran, and {@code updateOrderStatus} assigned whatever it
 * was given. The damaging move is not the obvious one. CANCELLED to PAID
 * re-activates an order whose units were already returned to the catalogue,
 * and nothing takes them again.
 *
 * <p>Stock now lives in Product and is returned through {@link StockReservations}.
 * A small fake stands in for it, so the arithmetic below still reads as units on
 * a shelf. Its release is deliberately not idempotent, unlike the real one: that
 * is what lets these tests catch Order itself releasing twice, which Product's
 * idempotency would otherwise hide.
 */
@ExtendWith(MockitoExtension.class)
class OrderStatusTransitionTest {

	private static final int ORDER_ID = 1;
	private static final int PRODUCT_ID = 7;
	private static final int ORDERED_QUANTITY = 3;
	private static final int STOCK_ON_HAND = 10;

	/**
	 * Product's stock, reduced to what these tests need: units on a shelf, and
	 * what each order took. Release adds the order's units back every time it is
	 * called, so calling it twice shows up as stock counted twice.
	 */
	private static final class ShelfStock implements StockReservations {
		final Map<Integer, Integer> shelf = new HashMap<>();
		final Map<Integer, Line> taken = new HashMap<>();

		@Override
		public List<ReservedLine> reserve(int reservationId, List<Line> lines) {
			throw new UnsupportedOperationException("these tests start from an order already placed");
		}

		@Override
		public void release(int reservationId) {
			Line line = taken.get(reservationId);
			if (line != null) {
				shelf.merge(line.productId(), line.quantity(), Integer::sum);
			}
		}

		int quantity(int productId) {
			return shelf.get(productId);
		}
	}

	@Mock
	private OrderDao orderDao;
	@Mock
	private UserDirectory userDirectory;

	private ShelfStock stock;
	private OrderService orderService;
	private Order order;

	@BeforeEach
	void setUp() {
		// An order already placed: its units are off the shelf, held by it.
		stock = new ShelfStock();
		stock.shelf.put(PRODUCT_ID, STOCK_ON_HAND);
		stock.taken.put(ORDER_ID, new StockReservations.Line(PRODUCT_ID, ORDERED_QUANTITY));
		orderService = new OrderService(orderDao, userDirectory, stock, ImmediateTransactions.template(),
				orderId -> { });

		OrderItem item = new OrderItem(PRODUCT_ID, ORDERED_QUANTITY);
		item.setPrice(new BigDecimal("3.00"));

		order = new Order();
		order.setId(ORDER_ID);
		order.setCustomerId(1);
		order.setTotalAmount(new BigDecimal("9.00"));
		order.addItem(item);

		lenient().when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(order));
		lenient().when(orderDao.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));
	}

	// ------------------------------------------------------------- legal moves

	@ParameterizedTest
	@CsvSource({
			"CREATED, PAID",
			"CREATED, FAILED",
			"CREATED, CANCELLED",
			"FAILED,  CANCELLED",
			"PAID,    SHIPPED",
			"PAID,    REFUNDED",
			"PAID,    CANCELLED",
			"SHIPPED, DELIVERED"
	})
	void allowsALegalMove(OrderStatus from, OrderStatus to) {
		order.setStatus(from);

		assertEquals(to, orderService.updateOrderStatus(ORDER_ID, to).getStatus());
	}

	// ----------------------------------------------------------- illegal moves

	@ParameterizedTest
	@CsvSource({
			// The expensive one: the units were returned when it was cancelled,
			// and re-activating the order does not take them again.
			"CANCELLED, PAID",
			"CANCELLED, SHIPPED",
			"REFUNDED,  PAID",
			// Reversing a delivery.
			"DELIVERED, CREATED",
			"DELIVERED, SHIPPED",
			// Skipping dispatch entirely.
			"CREATED,   DELIVERED",
			"CREATED,   SHIPPED",
			// Shipping something nobody paid for.
			"FAILED,    SHIPPED",
			// Bug 2: a FAILED order's stock has gone back; paying for it now would
			// sell units it no longer holds. Such a payment is refunded instead.
			"FAILED,    PAID",
			// Refunding money that was never taken.
			"CREATED,   REFUNDED",
			// A shipped order is past the point of cancellation.
			"SHIPPED,   CANCELLED"
	})
	void refusesAnIllegalMove(OrderStatus from, OrderStatus to) {
		order.setStatus(from);

		BusinessRuleException thrown = assertThrows(BusinessRuleException.class,
				() -> orderService.updateOrderStatus(ORDER_ID, to));

		assertTrue(thrown.getMessage().contains(from.name()) && thrown.getMessage().contains(to.name()),
				"the message should name both statuses, was: " + thrown.getMessage());
		assertEquals(from, order.getStatus(), "a refused move must not change the order");
		verify(orderDao, never()).save(any(Order.class));
	}

	@ParameterizedTest
	@EnumSource(value = OrderStatus.class, names = { "DELIVERED", "CANCELLED", "REFUNDED" })
	void treatsTerminalStatusesAsFinal(OrderStatus terminal) {
		assertTrue(terminal.isTerminal());
		for (OrderStatus next : OrderStatus.values()) {
			assertFalse(terminal.canTransitionTo(next),
					terminal + " is terminal but claimed it could become " + next);
		}
	}

	// ------------------------------------------------------------------- stock

	@Test
	void returnsStockWhenAnOrderStopsHoldingIt() {
		order.setStatus(OrderStatus.PAID);

		orderService.updateOrderStatus(ORDER_ID, OrderStatus.REFUNDED);

		assertEquals(STOCK_ON_HAND + ORDERED_QUANTITY, stock.quantity(PRODUCT_ID),
				"refunding released the money, so it must release the units too");
	}

	@Test
	void returnsStockWhenPaymentFails() {
		order.setStatus(OrderStatus.CREATED);

		orderService.updateOrderStatus(ORDER_ID, OrderStatus.FAILED);

		assertEquals(STOCK_ON_HAND + ORDERED_QUANTITY, stock.quantity(PRODUCT_ID));
	}

	@Test
	void doesNotReturnStockTwiceWhenAFailedOrderIsThenCancelled() {
		order.setStatus(OrderStatus.CREATED);
		orderService.updateOrderStatus(ORDER_ID, OrderStatus.FAILED);
		int afterFailure = stock.quantity(PRODUCT_ID);

		orderService.cancelOrder(ORDER_ID);

		// Cancelling tidies up an order that already released its units. A
		// second restore here would credit the catalogue for stock it took once
		// and hand it out twice - the mirror image of overselling.
		assertEquals(afterFailure, stock.quantity(PRODUCT_ID),
				"stock was restored twice for one order");
	}

	@Test
	void stillReturnsStockWhenACreatedOrderIsCancelled() {
		order.setStatus(OrderStatus.CREATED);

		orderService.cancelOrder(ORDER_ID);

		assertEquals(STOCK_ON_HAND + ORDERED_QUANTITY, stock.quantity(PRODUCT_ID));
	}

	// ------------------------------------------------------------------ no-ops

	@Test
	void acceptsTheStatusAnOrderAlreadyHas() {
		order.setStatus(OrderStatus.PAID);

		// A retried request should not fail because the first one worked.
		assertSame(order, orderService.updateOrderStatus(ORDER_ID, OrderStatus.PAID));
		assertEquals(STOCK_ON_HAND, stock.quantity(PRODUCT_ID), "a no-op must not touch stock");
	}
}

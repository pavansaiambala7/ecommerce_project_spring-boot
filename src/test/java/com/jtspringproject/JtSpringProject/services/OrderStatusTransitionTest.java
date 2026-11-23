package com.jtspringproject.JtSpringProject.services;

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
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.jtspringproject.JtSpringProject.dao.OrderDao;
import com.jtspringproject.JtSpringProject.dao.productDao;
import com.jtspringproject.JtSpringProject.dao.userDao;
import com.jtspringproject.JtSpringProject.exception.BusinessRuleException;
import com.jtspringproject.JtSpringProject.models.Order;
import com.jtspringproject.JtSpringProject.models.Order.OrderStatus;
import com.jtspringproject.JtSpringProject.models.OrderItem;
import com.jtspringproject.JtSpringProject.models.Product;
import com.jtspringproject.JtSpringProject.models.User;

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
 */
@ExtendWith(MockitoExtension.class)
class OrderStatusTransitionTest {

	private static final int ORDER_ID = 1;
	private static final int PRODUCT_ID = 7;
	private static final int ORDERED_QUANTITY = 3;
	private static final int STOCK_ON_HAND = 10;

	@Mock
	private OrderDao orderDao;
	@Mock
	private userDao userDao;
	@Mock
	private productDao productDao;

	@InjectMocks
	private OrderService orderService;

	private Order order;
	private Product product;

	@BeforeEach
	void setUp() {
		User customer = new User();
		customer.setId(1);

		product = new Product();
		product.setId(PRODUCT_ID);
		product.setName("Apple");
		product.setPrice(new BigDecimal("3.00"));
		product.setQuantity(STOCK_ON_HAND);

		OrderItem item = new OrderItem();
		item.setProduct(product);
		item.setQuantity(ORDERED_QUANTITY);
		item.setPrice(product.getPrice());

		order = new Order();
		order.setId(ORDER_ID);
		order.setCustomer(customer);
		order.setTotalAmount(new BigDecimal("9.00"));
		order.addItem(item);

		lenient().when(orderDao.findWithItemsById(ORDER_ID)).thenReturn(Optional.of(order));
		lenient().when(orderDao.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));
		lenient().when(productDao.findWithLockById(PRODUCT_ID)).thenReturn(Optional.of(product));
	}

	// ------------------------------------------------------------- legal moves

	@ParameterizedTest
	@CsvSource({
			"CREATED, PAID",
			"CREATED, FAILED",
			"CREATED, CANCELLED",
			"FAILED,  PAID",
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

		assertEquals(STOCK_ON_HAND + ORDERED_QUANTITY, product.getQuantity(),
				"refunding released the money, so it must release the units too");
	}

	@Test
	void returnsStockWhenPaymentFails() {
		order.setStatus(OrderStatus.CREATED);

		orderService.updateOrderStatus(ORDER_ID, OrderStatus.FAILED);

		assertEquals(STOCK_ON_HAND + ORDERED_QUANTITY, product.getQuantity());
	}

	@Test
	void doesNotReturnStockTwiceWhenAFailedOrderIsThenCancelled() {
		order.setStatus(OrderStatus.CREATED);
		orderService.updateOrderStatus(ORDER_ID, OrderStatus.FAILED);
		int afterFailure = product.getQuantity();

		orderService.cancelOrder(ORDER_ID);

		// Cancelling tidies up an order that already released its units. A
		// second restore here would credit the catalogue for stock it took once
		// and hand it out twice - the mirror image of overselling.
		assertEquals(afterFailure, product.getQuantity(),
				"stock was restored twice for one order");
	}

	@Test
	void stillReturnsStockWhenACreatedOrderIsCancelled() {
		order.setStatus(OrderStatus.CREATED);

		orderService.cancelOrder(ORDER_ID);

		assertEquals(STOCK_ON_HAND + ORDERED_QUANTITY, product.getQuantity());
	}

	// ------------------------------------------------------------------ no-ops

	@Test
	void acceptsTheStatusAnOrderAlreadyHas() {
		order.setStatus(OrderStatus.PAID);

		// A retried request should not fail because the first one worked.
		assertSame(order, orderService.updateOrderStatus(ORDER_ID, OrderStatus.PAID));
		assertEquals(STOCK_ON_HAND, product.getQuantity(), "a no-op must not touch stock");
	}
}

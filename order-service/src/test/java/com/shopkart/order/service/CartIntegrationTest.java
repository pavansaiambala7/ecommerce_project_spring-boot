package com.shopkart.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ServiceUnavailableException;
import com.shopkart.order.support.StubCatalogue;
import com.shopkart.order.support.StubUserDirectory;
import com.shopkart.order.client.UserDirectory.DeliveryAddress;
import com.shopkart.order.dto.CartResponse;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.OrderItem;
import com.shopkart.order.model.ShippingAddress;
import com.shopkart.support.PostgresTestBase;

/**
 * Cart changes against a real database.
 *
 * <p>These exist because the mocked service tests could not see the bug they
 * now cover: removing an item called the repository's delete, the test verified
 * that call, and the row still came back. {@code Cart.items} cascades ALL, so
 * with the cart loaded and still holding the line, the cascade re-saved it at
 * flush time - visible only when something actually reads the row back.
 */
@SpringBootTest
@ActiveProfiles("test")
class CartIntegrationTest extends PostgresTestBase {

	private final cartService cartService;
	private final OrderService orderService;
	private final StubUserDirectory users;
	private final StubCatalogue catalogue;
	private final JdbcTemplate jdbc;

	CartIntegrationTest(cartService cartService, OrderService orderService, StubUserDirectory users,
			StubCatalogue catalogue, JdbcTemplate jdbc) {
		this.cartService = cartService;
		this.orderService = orderService;
		this.users = users;
		this.catalogue = catalogue;
		this.jdbc = jdbc;
	}

	private int customerId;
	private int firstProductId;
	private int secondProductId;

	@BeforeEach
	void setUp() {
		customerId = StubUserDirectory.LISA;
		catalogue.reset();
		firstProductId = StubCatalogue.APPLES;
		secondProductId = StubCatalogue.MANGOES;
		cartService.clear(customerId);
	}

	@AfterEach
	void tearDown() {
		cartService.clear(customerId);
		jdbc.update("DELETE FROM order_items WHERE order_id IN (SELECT id FROM orders WHERE ship_pincode = '560091')");
		jdbc.update("DELETE FROM orders WHERE ship_pincode = '560091'");
	}

	private List<Integer> productIdsInCart() {
		return jdbc.queryForList(
				"SELECT product_id FROM cart_product cp JOIN cart c ON c.id = cp.cart_id WHERE c.customer_id = ?",
				Integer.class, customerId);
	}

	@Test
	void removeItem_shouldActuallyDeleteTheRow() {
		cartService.addItem(customerId, firstProductId, 2);
		cartService.addItem(customerId, secondProductId, 1);
		assertEquals(2, productIdsInCart().size());

		cartService.removeItem(customerId, firstProductId);

		// Read from the database, not from the returned object: the bug this
		// covers reported success while leaving the row in place.
		assertEquals(List.of(secondProductId), productIdsInCart());
		assertEquals(1, cartService.getItems(customerId).size());
	}

	@Test
	void removeItem_shouldLeaveTheTotalMatchingWhatIsLeft() {
		cartService.addItem(customerId, firstProductId, 2);
		cartService.addItem(customerId, secondProductId, 3);

		cartService.removeItem(customerId, firstProductId);

		// Checked on the cart as the storefront receives it, with live prices.
		CartResponse cart = cartService.view(customerId);
		CartResponse.Item remaining = cart.getItems().stream()
				.filter(line -> line.getProductId() == secondProductId)
				.findFirst().orElseThrow();
		assertEquals(1, cart.getItems().size());
		assertEquals(0, remaining.getLineTotal().compareTo(cart.getTotal()));
	}

	@Test
	void clear_shouldEmptyTheCart() {
		cartService.addItem(customerId, firstProductId, 1);
		cartService.addItem(customerId, secondProductId, 1);

		cartService.clear(customerId);

		assertTrue(productIdsInCart().isEmpty());
	}

	@Test
	void checkout_shouldEmptyTheCart() {
		int addressId = users.addAddress(customerId, new DeliveryAddress("Asha Rao", "9876543210",
				"8, Church Street", null, null, "Bengaluru", "Karnataka", "560091"));

		cartService.addItem(customerId, firstProductId, 1);
		cartService.checkout(customerId, addressId);

		assertTrue(productIdsInCart().isEmpty(), "an ordered cart is emptied");
	}

	/**
	 * Moved from StorefrontIntegrationTest when the catalogue left: the order
	 * keeps a copy of the address, so editing the address book afterwards must
	 * not move the parcel.
	 */
	@Test
	void checkout_shouldFreezeTheAddressOntoTheOrder() {
		int home = users.addAddress(customerId, new DeliveryAddress("Asha Rao", "9876543210", "42, 5th Cross",
				"Koramangala", null, "Bengaluru", "Karnataka", "560091"));
		cartService.addItem(customerId, firstProductId, 1);
		Order order = cartService.checkout(customerId, home);
		// Readable once checkout has returned and its transactions have ended, as
		// the controller reads it to build the response.
		assertEquals(1, order.getItems().size());
		assertEquals("Fresh Red Apples (1kg)", order.getItems().get(0).getProductName());

		users.replaceAddress(home, new DeliveryAddress("Asha Rao", "9876543210", "Somewhere else entirely",
				"Koramangala", null, "Bengaluru", "Karnataka", "560091"));

		String shippedTo = jdbc.queryForObject("SELECT ship_line1 FROM orders WHERE id = ?", String.class,
				order.getId());
		assertEquals("42, 5th Cross", shippedTo);
	}

	/**
	 * Moved from OrderConcurrencyTest, whose stock races went to Product with the
	 * stock. The order row is written before its stock is reserved, because the
	 * reservation is keyed by the order id. When the stock cannot be taken the
	 * whole transaction must roll back, or a short-stock checkout would leave an
	 * order behind that holds nothing and that the customer never placed.
	 */
	@Test
	void anOrderWhoseStockCannotBeTakenLeavesNoOrderBehind() {
		catalogue.setStock(firstProductId, 1);
		int ordersBefore = markerOrders();

		OrderItem wantsFive = new OrderItem(firstProductId, 5);
		assertThrows(BusinessRuleException.class,
				() -> orderService.createOrder(customerId, List.of(wantsFive), markerAddress()));

		assertEquals(ordersBefore, markerOrders(), "the order saved before reserving must roll back with it");
		assertEquals(1, catalogue.stock(firstProductId), "and no stock may be taken");
	}

	/**
	 * Product unreachable at checkout: the order stays RESERVING rather than
	 * vanishing or pretending to be placed, and the sweeper later cancels it and
	 * gives back whatever stock might have been taken.
	 */
	@Test
	void aCheckoutThatCannotReachProductIsSweptUp() {
		int before = catalogue.stock(firstProductId);
		catalogue.goDown();

		assertThrows(ServiceUnavailableException.class,
				() -> orderService.createOrder(customerId, List.of(new OrderItem(firstProductId, 1)), markerAddress()));
		assertEquals(List.of("RESERVING"), jdbc.queryForList(
				"SELECT status FROM orders WHERE ship_pincode = '560091'", String.class));

		assertEquals(0, orderService.cancelStalledReservations(Duration.ofMinutes(2)), "too fresh to sweep");
		assertEquals(1, orderService.cancelStalledReservations(Duration.ZERO));

		assertEquals(List.of("CANCELLED"), jdbc.queryForList(
				"SELECT status FROM orders WHERE ship_pincode = '560091'", String.class));
		assertEquals(before, catalogue.stock(firstProductId));
	}

	/**
	 * Bug 2: an order nobody pays for held its stock forever. After the expiry
	 * window it is cancelled and the stock goes back; a paid order is left alone.
	 */
	@Test
	void anUnpaidOrderExpiresAndItsStockComesBack() {
		int before = catalogue.stock(firstProductId);
		Order unpaid = orderService.createOrder(customerId, List.of(new OrderItem(firstProductId, 2)), markerAddress());
		Order paid = orderService.createOrder(customerId, List.of(new OrderItem(firstProductId, 1)), markerAddress());
		orderService.recordPaymentSucceeded(paid.getId(), 900);
		jdbc.update("UPDATE orders SET created_at = created_at - interval '31 minutes' WHERE ship_pincode = '560091'");

		assertEquals(1, orderService.expireUnpaidOrders(Duration.ofMinutes(30)));

		assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class,
				unpaid.getId()));
		assertEquals("PAID", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class,
				paid.getId()));
		assertEquals(before - 1, catalogue.stock(firstProductId), "the unpaid order's two units are back");
	}

	@Test
	void anUnpaidOrderInsideTheWindowIsKept() {
		Order unpaid = orderService.createOrder(customerId, List.of(new OrderItem(firstProductId, 1)), markerAddress());

		assertEquals(0, orderService.expireUnpaidOrders(Duration.ofMinutes(30)));
		assertEquals("CREATED", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class,
				unpaid.getId()));
	}

	private int markerOrders() {
		return jdbc.queryForObject("SELECT count(*) FROM orders WHERE ship_pincode = '560091'", Integer.class);
	}

	private static ShippingAddress markerAddress() {
		ShippingAddress address = new ShippingAddress();
		address.setName("Race Tester");
		address.setPhone("9876543210");
		address.setLine1("1 Test Street");
		address.setCity("Bengaluru");
		address.setState("Karnataka");
		address.setPincode("560091");
		return address;
	}
}

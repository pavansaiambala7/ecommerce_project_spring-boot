package com.shopkart.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.order.model.OrderItem;
import com.shopkart.order.model.ShippingAddress;
import com.shopkart.support.PostgresTestBase;

/**
 * Proves the stock row lock actually prevents overselling.
 *
 * <p>{@code OrderService.createOrder} reserves stock through Product's
 * {@code StockReservationService}, which reads each row with
 * {@code findWithLockById}, a {@code PESSIMISTIC_WRITE} read. These tests drive
 * that whole path from the order side against a real database, so they hold
 * whichever side of the service boundary the lock lives on. Unit tests can
 * only assert that the locking method was the one called. That
 * verifies the wiring, not the behaviour: a check-then-decrement without the
 * lock passes those tests and still oversells, because the failure needs two
 * transactions interleaving between the read and the write.
 *
 * <p>So these tests create that interleaving. Several threads are released at
 * the same instant against a deliberately scarce product, and the assertion is
 * on the outcome rather than on which method was invoked: stock never goes
 * negative, and the number of orders that succeed equals the number of units
 * that existed.
 *
 * <p>Without the lock these fail, and they fail intermittently - which is the
 * point. A race that reproduces four times in five is still a bug, and a test
 * that only sometimes catches it is still worth more than one that never does.
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderConcurrencyTest extends PostgresTestBase {

	/**
	 * Threads racing for the same row. Comfortably more than the default Hikari
	 * pool of ten, so the test also exercises the case where a thread waits for
	 * a connection rather than for the lock.
	 */
	private static final int CONTENDERS = 12;

	/** Marks the rows these tests create, so cleanup can find exactly them. */
	private static final String MARKER_PINCODE = "560099";

	private final OrderService orderService;
	private final JdbcTemplate jdbc;

	OrderConcurrencyTest(OrderService orderService, JdbcTemplate jdbc) {
		this.orderService = orderService;
		this.jdbc = jdbc;
	}

	private int customerId;
	private int productId;
	private int originalQuantity;

	@BeforeEach
	void setUp() {
		customerId = jdbc.queryForObject("SELECT id FROM customer WHERE username = 'lisa'", Integer.class);
		productId = jdbc.queryForObject(
				"SELECT product_id FROM product ORDER BY product_id LIMIT 1", Integer.class);
		originalQuantity = jdbc.queryForObject(
				"SELECT quantity FROM product WHERE product_id = ?", Integer.class, productId);
	}

	@AfterEach
	void tearDown() {
		jdbc.update("""
				DELETE FROM order_items WHERE order_id IN
				    (SELECT id FROM orders WHERE ship_pincode = ?)
				""", MARKER_PINCODE);
		jdbc.update("DELETE FROM orders WHERE ship_pincode = ?", MARKER_PINCODE);
		jdbc.update("UPDATE product SET quantity = ? WHERE product_id = ?", originalQuantity, productId);
	}

	@Test
	void lastUnitIsSoldToExactlyOneOfManySimultaneousBuyers() throws Exception {
		stockShouldBe(1);

		Outcome outcome = raceForOneUnitEach(CONTENDERS);

		assertEquals(1, outcome.succeeded(),
				"exactly one buyer should get the last unit, not " + outcome.succeeded());
		assertEquals(CONTENDERS - 1, outcome.rejected(),
				"every other buyer should be rejected for insufficient stock");
		assertEquals(0, outcome.unexpected(),
				"no buyer should fail for a reason other than stock: " + outcome.firstUnexpected());
		assertEquals(0, remainingStock(), "stock should be exhausted, not negative or left over");
	}

	@Test
	void concurrentBuyersNeverOversellALimitedRun() throws Exception {
		int units = 5;
		stockShouldBe(units);

		Outcome outcome = raceForOneUnitEach(CONTENDERS);

		assertEquals(units, outcome.succeeded(),
				"exactly the available units should sell, not " + outcome.succeeded());
		assertEquals(CONTENDERS - units, outcome.rejected());
		assertEquals(0, outcome.unexpected(), "unexpected failure: " + outcome.firstUnexpected());
		assertEquals(0, remainingStock());
	}

	/**
	 * The order row is written before its stock is reserved, because the
	 * reservation is keyed by the order id. When the stock cannot be taken the
	 * whole transaction must roll back, or a short-stock checkout would leave an
	 * order behind that holds nothing and that the customer never placed. This used
	 * to be asserted in OrderServiceTest as "the order is never saved"; with mocks
	 * there is no transaction to roll back, so it is asserted here.
	 */
	@Test
	void anOrderWhoseStockCannotBeTakenLeavesNoOrderBehind() {
		stockShouldBe(1);
		int ordersBefore = markerOrders();

		assertThrows(BusinessRuleException.class,
				() -> orderService.createOrder(customerId, List.of(itemFor(5)), markerAddress()));

		assertEquals(ordersBefore, markerOrders(), "the order saved before reserving must roll back with it");
		assertEquals(1, remainingStock(), "and no stock may be taken");
	}

	private int markerOrders() {
		return jdbc.queryForObject("SELECT count(*) FROM orders WHERE ship_pincode = ?", Integer.class,
				MARKER_PINCODE);
	}

	@Test
	void stockNeverGoesNegativeWhenBuyersWantDifferentAmounts() throws Exception {
		// Ten units, and buyers asking for one, two or three of them. The total
		// demanded is far more than exists, so the only safe outcome is that
		// whatever sold adds up to at most ten.
		stockShouldBe(10);

		AtomicInteger unitsSold = new AtomicInteger();
		runConcurrently(CONTENDERS, index -> {
			int wanted = (index % 3) + 1;
			orderService.createOrder(customerId, List.of(itemFor(wanted)), markerAddress());
			unitsSold.addAndGet(wanted);
		});

		int remaining = remainingStock();
		assertTrue(remaining >= 0, "stock went negative: " + remaining);
		assertEquals(10, unitsSold.get() + remaining,
				"units sold plus units left should equal the units that existed");
	}

	// ------------------------------------------------------------------ helpers

	/** What a race produced, from the point of view of the buyers. */
	private record Outcome(int succeeded, int rejected, int unexpected, String firstUnexpected) {
	}

	private Outcome raceForOneUnitEach(int buyers) throws Exception {
		AtomicInteger succeeded = new AtomicInteger();
		AtomicInteger rejected = new AtomicInteger();
		AtomicInteger unexpected = new AtomicInteger();
		StringBuffer firstUnexpected = new StringBuffer();

		runConcurrently(buyers, index -> {
			try {
				orderService.createOrder(customerId, List.of(itemFor(1)), markerAddress());
				succeeded.incrementAndGet();
			} catch (BusinessRuleException e) {
				// The expected loser's result: the row was read under lock and
				// the stock had already gone.
				rejected.incrementAndGet();
			} catch (Exception e) {
				unexpected.incrementAndGet();
				synchronized (firstUnexpected) {
					if (firstUnexpected.isEmpty()) {
						firstUnexpected.append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());
					}
				}
			}
		});

		return new Outcome(succeeded.get(), rejected.get(), unexpected.get(),
				firstUnexpected.isEmpty() ? "none" : firstUnexpected.toString());
	}

	/**
	 * Runs {@code task} on {@code threads} threads released together.
	 *
	 * <p>The start latch matters. Submitting the tasks is not enough: the pool
	 * creates its threads lazily, so the first task can finish before the last
	 * one has a thread at all, and the race the test exists to create never
	 * happens. Every thread blocks on the gate until all of them are parked on
	 * it, and only then is it opened.
	 */
	private void runConcurrently(int threads, ThrowingIntConsumer task) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch gate = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(threads);
		try {
			for (int i = 0; i < threads; i++) {
				int index = i;
				pool.submit(() -> {
					ready.countDown();
					try {
						gate.await();
						task.accept(index);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					} catch (Exception e) {
						// Swallowed deliberately: callers that care about
						// failures count them inside the task itself. A throw
						// here would only be reported as a dead Future.
					} finally {
						done.countDown();
					}
				});
			}
			assertTrue(ready.await(20, TimeUnit.SECONDS), "threads did not reach the start gate");
			gate.countDown();
			assertTrue(done.await(60, TimeUnit.SECONDS), "threads did not finish; suspect a deadlock");
		} finally {
			pool.shutdownNow();
		}
	}

	@FunctionalInterface
	private interface ThrowingIntConsumer {
		void accept(int index) throws Exception;
	}

	/**
	 * Sets stock directly in SQL rather than through the repository, so the
	 * value the racing transactions read is the one in the row and not a copy
	 * cached in a persistence context this test still holds open.
	 */
	private void stockShouldBe(int quantity) {
		jdbc.update("UPDATE product SET quantity = ? WHERE product_id = ?", quantity, productId);
	}

	private int remainingStock() {
		return jdbc.queryForObject("SELECT quantity FROM product WHERE product_id = ?", Integer.class, productId);
	}

	/**
	 * An order line is a product id and a quantity; the row itself is read and
	 * locked by Product when the stock is reserved, which is what this races.
	 */
	private OrderItem itemFor(int quantity) {
		return new OrderItem(productId, quantity);
	}

	private ShippingAddress markerAddress() {
		ShippingAddress address = new ShippingAddress();
		address.setName("Concurrency Test");
		address.setPhone("9999999999");
		address.setLine1("1 Race Condition Road");
		address.setCity("Bengaluru");
		address.setState("Karnataka");
		address.setPincode(MARKER_PINCODE);
		return address;
	}
}

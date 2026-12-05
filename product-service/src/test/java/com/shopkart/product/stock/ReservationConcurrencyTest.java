package com.shopkart.product.stock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;

import com.shopkart.support.PostgresTestBase;
import com.shopkart.support.TestTokens;

/**
 * Proves the stock row lock actually prevents overselling, now that the lock
 * lives behind Product's reservation API.
 *
 * <p>These tests began in the monolith as OrderConcurrencyTest, racing
 * {@code OrderService.createOrder}. Order no longer touches product rows; every
 * order's stock is taken by {@code POST /internal/reservations}, so the race is
 * now run against that endpoint, over HTTP, with a service token, exactly as
 * Order calls it. The assertions are the same: stock never goes negative, and
 * the number of buyers who succeed equals the number of units that existed.
 *
 * <p>Unit tests can only assert that the locking method was the one called.
 * That verifies the wiring, not the behaviour: a check-then-decrement without
 * the lock passes those tests and still oversells, because the failure needs
 * two transactions interleaving between the read and the write. So these tests
 * create that interleaving, and they fail intermittently without the lock -
 * which is the point.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestTokens.class)
@ActiveProfiles("test")
class ReservationConcurrencyTest extends PostgresTestBase {

	/**
	 * Threads racing for the same row. Comfortably more than the connection pool,
	 * so the test also exercises the case where a request waits for a connection
	 * rather than for the lock.
	 */
	private static final int CONTENDERS = 20;

	/** Reservation ids these tests use, so cleanup can find exactly them. */
	private static final int FIRST_ID = 700_000;

	private final JdbcTemplate jdbc;
	private final RestClient http;
	private final AtomicInteger nextReservation = new AtomicInteger(FIRST_ID);

	ReservationConcurrencyTest(JdbcTemplate jdbc, @LocalServerPort int port) {
		this.jdbc = jdbc;
		this.http = RestClient.builder().baseUrl("http://localhost:" + port)
				.defaultHeaders(headers -> headers.setBearerAuth(TestTokens.serviceToken("order")))
				.build();
	}

	private int productId;
	private int originalQuantity;

	@BeforeEach
	void setUp() {
		productId = jdbc.queryForObject("SELECT product_id FROM product ORDER BY product_id LIMIT 1", Integer.class);
		originalQuantity = jdbc.queryForObject("SELECT quantity FROM product WHERE product_id = ?", Integer.class,
				productId);
	}

	@AfterEach
	void tearDown() {
		jdbc.update("DELETE FROM stock_reservation WHERE reservation_id >= ? AND reservation_id < ?", FIRST_ID,
				FIRST_ID + 100_000);
		jdbc.update("UPDATE product SET quantity = ? WHERE product_id = ?", originalQuantity, productId);
	}

	@Test
	void lastUnitIsSoldToExactlyOneOfManySimultaneousBuyers() throws Exception {
		stockShouldBe(1);

		Outcome outcome = raceForOneUnitEach(CONTENDERS);

		assertEquals(1, outcome.succeeded(), "exactly one buyer should get the last unit, not " + outcome.succeeded());
		assertEquals(CONTENDERS - 1, outcome.rejected(), "every other buyer should be refused for insufficient stock");
		assertEquals(0, outcome.unexpected(), "no buyer should fail for a reason other than stock: " + outcome.firstUnexpected());
		assertEquals(0, remainingStock(), "stock should be exhausted, not negative or left over");
	}

	/** Twenty buyers at once for the last five units: five sell, fifteen are refused, none oversold. */
	@Test
	void twentyBuyersForTheLastFiveUnitsBuyExactlyFive() throws Exception {
		int units = 5;
		stockShouldBe(units);

		Outcome outcome = raceForOneUnitEach(CONTENDERS);

		assertEquals(units, outcome.succeeded(), "exactly the available units should sell, not " + outcome.succeeded());
		assertEquals(CONTENDERS - units, outcome.rejected());
		assertEquals(0, outcome.unexpected(), "unexpected failure: " + outcome.firstUnexpected());
		assertEquals(0, remainingStock());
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
			if (reserve(nextReservation.getAndIncrement(), wanted).is2xxSuccessful()) {
				unitsSold.addAndGet(wanted);
			}
		});

		int remaining = remainingStock();
		assertTrue(remaining >= 0, "stock went negative: " + remaining);
		assertEquals(10, unitsSold.get() + remaining, "units sold plus units left should equal the units that existed");
	}

	/**
	 * Order retries a reservation that timed out, and a retry can arrive while the
	 * first attempt is still running. However many copies race, the stock is
	 * taken once.
	 */
	@Test
	void aReservationRetriedConcurrentlyTakesTheStockOnce() throws Exception {
		stockShouldBe(10);
		int reservationId = nextReservation.getAndIncrement();

		AtomicInteger succeeded = new AtomicInteger();
		runConcurrently(CONTENDERS, index -> {
			if (reserve(reservationId, 3).is2xxSuccessful()) {
				succeeded.incrementAndGet();
			}
		});

		assertEquals(CONTENDERS, succeeded.get(), "every copy should get the same answer");
		assertEquals(7, remainingStock(), "and the stock should be taken once");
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
			HttpStatusCode status = reserve(nextReservation.getAndIncrement(), 1);
			if (status.is2xxSuccessful()) {
				succeeded.incrementAndGet();
			} else if (status.value() == 409) {
				// The expected loser's result: the row was read under lock and
				// the stock had already gone.
				rejected.incrementAndGet();
			} else {
				unexpected.incrementAndGet();
				synchronized (firstUnexpected) {
					if (firstUnexpected.isEmpty()) {
						firstUnexpected.append("HTTP ").append(status.value());
					}
				}
			}
		});

		return new Outcome(succeeded.get(), rejected.get(), unexpected.get(),
				firstUnexpected.isEmpty() ? "none" : firstUnexpected.toString());
	}

	private HttpStatusCode reserve(int reservationId, int quantity) {
		return http.post().uri("/internal/reservations")
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("reservationId", reservationId,
						"lines", List.of(Map.of("productId", productId, "quantity", quantity))))
				.exchange((request, response) -> response.getStatusCode());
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
						// failures count them inside the task itself.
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
}

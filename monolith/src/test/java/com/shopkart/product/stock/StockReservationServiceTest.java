package com.shopkart.product.stock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.product.dao.productDao;
import com.shopkart.product.stock.StockReservationService.Line;
import com.shopkart.product.stock.StockReservationService.ReservedLine;
import com.shopkart.support.PostgresTestBase;

/**
 * Stock reservations against a real database.
 *
 * <p>These carry the assertions that used to sit in OrderServiceTest when Order
 * locked and decremented product rows itself - the quantity arithmetic and the
 * requirement that rows are read under lock - now at the service that owns the
 * rows. A real database rather than mocks, because the reservation is recorded
 * as jsonb and serialised with an advisory lock, and neither means anything
 * against a mock.
 */
@SpringBootTest
@ActiveProfiles("test")
class StockReservationServiceTest extends PostgresTestBase {

	/** Far above any order id the suite creates, so these never collide with one. */
	private static final int FIRST_ID = 900_001;

	private final StockReservationService reservations;
	private final JdbcTemplate jdbc;

	// Spied so the lock assertion can say which repository method read the row.
	@SpyBean
	private productDao productDao;

	private int apple;
	private int milk;
	private int appleStock;
	private int milkStock;

	StockReservationServiceTest(StockReservationService reservations, JdbcTemplate jdbc) {
		this.reservations = reservations;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void setUp() {
		List<Integer> ids = jdbc.queryForList("SELECT product_id FROM product ORDER BY product_id LIMIT 2",
				Integer.class);
		apple = ids.get(0);
		milk = ids.get(1);
		appleStock = stock(apple);
		milkStock = stock(milk);
	}

	@AfterEach
	void tearDown() {
		jdbc.update("DELETE FROM stock_reservation WHERE reservation_id >= ?", FIRST_ID);
		jdbc.update("UPDATE product SET quantity = ? WHERE product_id = ?", appleStock, apple);
		jdbc.update("UPDATE product SET quantity = ? WHERE product_id = ?", milkStock, milk);
	}

	private int stock(int productId) {
		return jdbc.queryForObject("SELECT quantity FROM product WHERE product_id = ?", Integer.class, productId);
	}

	private void setStock(int productId, int quantity) {
		jdbc.update("UPDATE product SET quantity = ? WHERE product_id = ?", quantity, productId);
	}

	private String status(int reservationId) {
		List<String> rows = jdbc.queryForList("SELECT status FROM stock_reservation WHERE reservation_id = ?",
				String.class, reservationId);
		return rows.isEmpty() ? null : rows.get(0);
	}

	@Test
	void reserve_shouldTakeTheStockAndReportPriceAndName() {
		setStock(apple, 40);
		BigDecimal price = jdbc.queryForObject("SELECT price FROM product WHERE product_id = ?", BigDecimal.class,
				apple);

		List<ReservedLine> lines = reservations.reserve(FIRST_ID, List.of(new Line(apple, 3)));

		assertEquals(37, stock(apple), "the reserved units come out of the catalogue");
		assertEquals(1, lines.size());
		assertEquals(0, price.compareTo(lines.get(0).unitPrice()));
		assertEquals("RESERVED", status(FIRST_ID));
	}

	/**
	 * Stock must be read under a row lock. A plain read lets two concurrent
	 * checkouts both observe sufficient stock and oversell. Moved here from
	 * OrderServiceTest with the lock it describes.
	 */
	@Test
	void reserve_shouldReadStockUnderLock() {
		setStock(apple, 40);

		reservations.reserve(FIRST_ID, List.of(new Line(apple, 1)));

		verify(productDao, atLeastOnce()).findWithLockById(apple);
		verify(productDao, never()).findById(anyInt());
		verify(productDao, never()).getProduct(anyInt());
	}

	@Test
	void reserve_shouldTakeNothingWhenAnyLineIsShort() {
		setStock(apple, 40);
		setStock(milk, 2);

		BusinessRuleException thrown = assertThrows(BusinessRuleException.class, () -> reservations.reserve(FIRST_ID,
				List.of(new Line(apple, 3), new Line(milk, 5))));

		assertTrue(thrown.getMessage().contains("(requested 5, available 2)"), thrown.getMessage());
		assertEquals(40, stock(apple), "all or nothing: the line that fitted must not be taken either");
		assertEquals(2, stock(milk));
		assertEquals(null, status(FIRST_ID), "a failed reservation leaves no record");
	}

	@Test
	void reserve_shouldRejectAnUnknownProduct() {
		assertThrows(ResourceNotFoundException.class,
				() -> reservations.reserve(FIRST_ID, List.of(new Line(Integer.MAX_VALUE, 1))));
	}

	/** A retry after a lost response must not take the stock twice. */
	@Test
	void reserve_shouldAnswerARepeatWithTheFirstResult() {
		setStock(apple, 40);

		List<ReservedLine> first = reservations.reserve(FIRST_ID, List.of(new Line(apple, 3)));
		List<ReservedLine> repeat = reservations.reserve(FIRST_ID, List.of(new Line(apple, 3)));

		assertEquals(37, stock(apple), "taken once");
		assertEquals(first, repeat);
	}

	/** Was OrderServiceTest asserting 37 went back to 40 on cancel. */
	@Test
	void release_shouldReturnTheStockOnce() {
		setStock(apple, 40);
		reservations.reserve(FIRST_ID, List.of(new Line(apple, 3)));

		reservations.release(FIRST_ID);
		reservations.release(FIRST_ID);

		assertEquals(40, stock(apple), "returned exactly once, however often release is called");
		assertEquals("RELEASED", status(FIRST_ID));
	}

	@Test
	void release_shouldIgnoreAReservationThatNeverExisted() {
		setStock(apple, 40);

		reservations.release(FIRST_ID + 1);

		assertEquals(40, stock(apple));
	}

	/**
	 * A late retry of a reservation its caller already gave up on and released
	 * would otherwise take stock for an order that no longer exists.
	 */
	@Test
	void reserve_shouldRefuseToReuseAReleasedReservation() {
		setStock(apple, 40);
		reservations.reserve(FIRST_ID, List.of(new Line(apple, 3)));
		reservations.release(FIRST_ID);

		assertThrows(BusinessRuleException.class,
				() -> reservations.reserve(FIRST_ID, List.of(new Line(apple, 3))));
		assertEquals(40, stock(apple));
	}
}

package com.shopkart.product.stock;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.product.dao.productDao;
import com.shopkart.product.model.Product;

/**
 * Takes stock for an order and gives it back.
 *
 * <p>This is the check-and-decrement that used to live in OrderService, moved to
 * the service that owns the product rows. It keeps the guarantee that made the
 * original safe - every product row is read and decremented under a
 * {@code SELECT ... FOR UPDATE} held to commit - and adds what a remote caller
 * needs: a record of exactly what was taken, so it can be given back without
 * trusting the caller to say how much, and so a retried request can be
 * recognised instead of taking the stock twice.
 *
 * <p>A reservation id is the order id, which makes both operations idempotent:
 * reserving the same id again returns the first result, and releasing a
 * reservation already released, or never made, does nothing.
 */
@Service
public class StockReservationService {

	public record Line(int productId, int quantity) {
	}

	public record ReservedLine(int productId, int quantity, BigDecimal unitPrice, String name, String imageUrl) {
	}

	private record Stored(boolean released, List<ReservedLine> lines) {
	}

	private static final TypeReference<List<ReservedLine>> LINES = new TypeReference<>() {
	};

	private final productDao productDao;
	private final JdbcTemplate jdbc;
	private final ObjectMapper objectMapper;

	public StockReservationService(productDao productDao, JdbcTemplate jdbc, ObjectMapper objectMapper) {
		this.productDao = productDao;
		this.jdbc = jdbc;
		this.objectMapper = objectMapper;
	}

	/**
	 * Takes stock for every line or for none.
	 *
	 * @return each line's unit price, name and photo at this moment, in the order
	 *         requested
	 */
	@Transactional
	public List<ReservedLine> reserve(int reservationId, List<Line> lines) {
		serialise(reservationId);

		Optional<Stored> existing = find(reservationId);
		if (existing.isPresent()) {
			// A late retry after the caller gave up and released must not take
			// the stock a second time, or it would be held by an order that no
			// longer exists.
			if (existing.get().released()) {
				throw new BusinessRuleException("Reservation " + reservationId + " has already been released.");
			}
			return existing.get().lines();
		}

		// Locked in ascending id order. Two checkouts that share products then
		// always queue for them in the same order, so neither can hold one row
		// while waiting for a row the other holds.
		Map<Integer, Product> locked = new TreeMap<>();
		for (Line line : lines) {
			locked.put(line.productId(), null);
		}
		for (Integer productId : new TreeSet<>(locked.keySet())) {
			productDao.findWithLockById(productId).ifPresentOrElse(
					product -> locked.put(productId, product), () -> locked.remove(productId));
		}

		// Checked in the order requested, as OrderService did, so the first problem
		// in the request is the one reported, with the same message as before.
		Map<Integer, Integer> remaining = new HashMap<>();
		locked.forEach((productId, product) -> remaining.put(productId, product.getQuantity()));
		List<ReservedLine> reserved = new ArrayList<>();
		for (Line line : lines) {
			Product product = locked.get(line.productId());
			if (product == null) {
				throw ResourceNotFoundException.of("Product", line.productId());
			}
			int available = remaining.get(line.productId());
			if (available < line.quantity()) {
				throw new BusinessRuleException("Insufficient stock for product: " + product.getName()
						+ " (requested " + line.quantity() + ", available " + available + ")");
			}
			remaining.put(line.productId(), available - line.quantity());
			reserved.add(new ReservedLine(line.productId(), line.quantity(), product.getPrice(),
					product.getName(), product.getImage()));
		}

		locked.forEach((productId, product) -> {
			product.setQuantity(remaining.get(productId));
			productDao.save(product);
		});
		jdbc.update("INSERT INTO stock_reservation (reservation_id, status, items) VALUES (?, 'RESERVED', CAST(? AS jsonb))",
				reservationId, toJson(reserved));
		return reserved;
	}

	/** Returns the stock taken by a reservation. */
	@Transactional
	public void release(int reservationId) {
		serialise(reservationId);

		Optional<Stored> stored = find(reservationId);
		if (stored.isEmpty() || stored.get().released()) {
			return;
		}

		Map<Integer, Integer> quantities = new TreeMap<>();
		for (ReservedLine line : stored.get().lines()) {
			quantities.merge(line.productId(), line.quantity(), Integer::sum);
		}
		// Ascending again, for the same reason as reserve(). A product deleted
		// since it was reserved has no stock to return to, so it is skipped.
		quantities.forEach((productId, quantity) -> productDao.findWithLockById(productId).ifPresent(product -> {
			product.setQuantity(product.getQuantity() + quantity);
			productDao.save(product);
		}));
		jdbc.update("UPDATE stock_reservation SET status = 'RELEASED', released_at = CURRENT_TIMESTAMP "
				+ "WHERE reservation_id = ?", reservationId);
	}

	/**
	 * Makes concurrent calls for the same reservation take turns. Without it, two
	 * simultaneous attempts at one reservation could both find nothing recorded
	 * and both start taking stock; the loser's insert would fail and roll back,
	 * but as an error rather than the "already done" answer it should get. The
	 * lock is per reservation id and released at commit.
	 */
	private void serialise(int reservationId) {
		jdbc.queryForObject("SELECT pg_advisory_xact_lock(?)", Object.class, (long) reservationId);
	}

	private Optional<Stored> find(int reservationId) {
		return jdbc.query("SELECT status, items::text AS items FROM stock_reservation WHERE reservation_id = ?",
				rs -> rs.next()
						? Optional.of(new Stored("RELEASED".equals(rs.getString("status")), fromJson(rs.getString("items"))))
						: Optional.<Stored>empty(),
				reservationId);
	}

	private String toJson(List<ReservedLine> lines) {
		try {
			return objectMapper.writeValueAsString(lines);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("Could not record reservation", e);
		}
	}

	private List<ReservedLine> fromJson(String json) {
		try {
			return objectMapper.readValue(json, LINES);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("Unreadable reservation", e);
		}
	}
}

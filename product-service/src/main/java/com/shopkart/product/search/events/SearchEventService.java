package com.shopkart.product.search.events;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Records searches and what shoppers did with their results, and reads them
 * back for the admin search-health page.
 *
 * <p>Events are queued in memory and written in batches every two seconds, so
 * neither a search nor a click waits on an INSERT. The queue is bounded: if the
 * database falls behind, events are dropped and counted
 * ({@code search.events.dropped}) rather than exhausting memory. Losing a few
 * seconds of events in a crash skews no metric that matters.
 *
 * <p>A click, add-to-cart or checkout is stored only if its search id belongs
 * to a search this service recorded. The endpoint that receives them is public
 * (anonymous shoppers search too), so without this anyone could post made-up
 * clicks and move the click-through rate.
 */
@Service
public class SearchEventService {

	private static final Logger log = LoggerFactory.getLogger(SearchEventService.class);

	public static final Set<String> CLIENT_TYPES = Set.of("click", "add_to_cart", "checkout");
	static final int MAX_QUEUED = 50_000;
	public static final int RETENTION_DAYS = 180;

	/** One row of search_event, as queued. */
	public record Event(UUID searchId, String type, Integer userId, String sessionId, String variant, String query,
			Long results, Integer latencyMs, Integer productId, Integer position, Boolean corrected,
			Instant at) {
	}

	private final JdbcTemplate jdbc;
	private final ConcurrentLinkedQueue<Event> queue = new ConcurrentLinkedQueue<>();
	private final AtomicInteger queued = new AtomicInteger();
	private final Counter searches;
	private final Counter zeroResults;
	private final Counter corrections;
	private final Counter clientEvents;
	private final Counter dropped;

	public SearchEventService(JdbcTemplate jdbc, MeterRegistry meters) {
		this.jdbc = jdbc;
		this.searches = meters.counter("search.requests");
		this.zeroResults = meters.counter("search.zero_results");
		this.corrections = meters.counter("search.corrections");
		this.clientEvents = meters.counter("search.events.client");
		this.dropped = meters.counter("search.events.dropped");
	}

	public void search(UUID searchId, Integer userId, String sessionId, String variant, String query, long results,
			int latencyMs, boolean corrected) {
		searches.increment();
		if (results == 0) {
			zeroResults.increment();
		}
		if (corrected) {
			corrections.increment();
		}
		offer(new Event(searchId, "search", userId, sessionId, variant, truncate(query, 200), results, latencyMs,
				null, null, corrected, Instant.now()));
	}

	/** A click, add-to-cart or checkout reported by the storefront. */
	public void client(UUID searchId, String type, Integer userId, String sessionId, int productId, Integer position) {
		if (!CLIENT_TYPES.contains(type)) {
			throw new IllegalArgumentException("Unknown event type " + type);
		}
		clientEvents.increment();
		offer(new Event(searchId, type, userId, sessionId, null, null, null, null, productId, position, null,
				Instant.now()));
	}

	private void offer(Event event) {
		if (queued.incrementAndGet() > MAX_QUEUED) {
			queued.decrementAndGet();
			dropped.increment();
			return;
		}
		queue.add(event);
	}

	@Scheduled(fixedDelayString = "${app.search.events-flush-ms:2000}")
	public void flush() {
		List<Event> searchesBatch = new ArrayList<>();
		List<Event> clientBatch = new ArrayList<>();
		Event e;
		while ((e = queue.poll()) != null) {
			queued.decrementAndGet();
			(e.type().equals("search") ? searchesBatch : clientBatch).add(e);
		}
		if (searchesBatch.isEmpty() && clientBatch.isEmpty()) {
			return;
		}
		try {
			// Searches first: a click in the same batch refers to one of them.
			jdbc.batchUpdate("""
					INSERT INTO search_event (search_id, type, user_id, session_id, variant, query, results,
					                          latency_ms, corrected, created_at)
					VALUES (?, 'search', ?, ?, ?, ?, ?, ?, ?, ?)""", searchesBatch, searchesBatch.size(), (ps, ev) -> {
				ps.setObject(1, ev.searchId());
				ps.setObject(2, ev.userId());
				ps.setString(3, ev.sessionId());
				ps.setString(4, ev.variant());
				ps.setString(5, ev.query());
				ps.setObject(6, ev.results());
				ps.setObject(7, ev.latencyMs());
				ps.setObject(8, ev.corrected());
				ps.setTimestamp(9, Timestamp.from(ev.at()));
			});
			jdbc.batchUpdate("""
					INSERT INTO search_event (search_id, type, user_id, session_id, variant, product_id, position,
					                          created_at)
					SELECT ?, ?, ?, ?, s.variant, ?, ?, ?
					FROM search_event s WHERE s.search_id = ? AND s.type = 'search'
					LIMIT 1""", clientBatch, clientBatch.size(), (ps, ev) -> {
				ps.setObject(1, ev.searchId());
				ps.setString(2, ev.type());
				ps.setObject(3, ev.userId());
				ps.setString(4, ev.sessionId());
				ps.setObject(5, ev.productId());
				ps.setObject(6, ev.position());
				ps.setTimestamp(7, Timestamp.from(ev.at()));
				ps.setObject(8, ev.searchId());
			});
		} catch (RuntimeException ex) {
			log.warn("Could not write {} search events: {}", searchesBatch.size() + clientBatch.size(),
					ex.getMessage());
		}
	}

	/** Search events are behaviour data: kept 180 days, then deleted, every night. */
	@Scheduled(cron = "${app.search.events-retention-cron:0 30 3 * * *}")
	public int deleteExpired() {
		int deleted = jdbc.update("DELETE FROM search_event WHERE created_at < CURRENT_TIMESTAMP - make_interval(days => ?)",
				RETENTION_DAYS);
		if (deleted > 0) {
			log.info("Deleted {} search events older than {} days", deleted, RETENTION_DAYS);
		}
		return deleted;
	}

	/**
	 * Search health over the last {@code hours}, overall and per A/B variant:
	 * volume, zero-result and correction rates, click-through, add-to-cart and
	 * checkout rates (per search), and latency percentiles.
	 */
	public Map<String, Object> health(int hours) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("hours", hours);
		out.put("variants", jdbc.query("""
				WITH s AS (
				    SELECT search_id, coalesce(variant, 'control') AS variant, results, latency_ms, corrected
				    FROM search_event
				    WHERE type = 'search' AND created_at >= CURRENT_TIMESTAMP - make_interval(hours => ?)
				), a AS (
				    SELECT search_id,
				           bool_or(type = 'click') AS clicked,
				           bool_or(type = 'add_to_cart') AS carted,
				           bool_or(type = 'checkout') AS bought
				    FROM search_event
				    WHERE type <> 'search' AND created_at >= CURRENT_TIMESTAMP - make_interval(hours => ?)
				    GROUP BY search_id
				)
				SELECT s.variant, count(*) AS searches,
				       avg(CASE WHEN s.results = 0 THEN 1.0 ELSE 0 END) AS zero_result_rate,
				       avg(CASE WHEN s.corrected THEN 1.0 ELSE 0 END) AS correction_rate,
				       avg(CASE WHEN a.clicked THEN 1.0 ELSE 0 END) AS click_through_rate,
				       avg(CASE WHEN a.carted THEN 1.0 ELSE 0 END) AS add_to_cart_rate,
				       avg(CASE WHEN a.bought THEN 1.0 ELSE 0 END) AS checkout_rate,
				       percentile_cont(0.5) WITHIN GROUP (ORDER BY s.latency_ms) AS p50_ms,
				       percentile_cont(0.95) WITHIN GROUP (ORDER BY s.latency_ms) AS p95_ms
				FROM s LEFT JOIN a ON a.search_id = s.search_id
				GROUP BY s.variant
				ORDER BY s.variant
				""", (rs, n) -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("variant", rs.getString("variant"));
			row.put("searches", rs.getLong("searches"));
			for (String c : List.of("zero_result_rate", "correction_rate", "click_through_rate", "add_to_cart_rate",
					"checkout_rate", "p50_ms", "p95_ms")) {
				row.put(camel(c), rs.getObject(c) == null ? null : rs.getDouble(c));
			}
			return row;
		}, hours, hours));
		out.put("topZeroResultQueries", jdbc.query("""
				SELECT query, count(*) AS searches FROM search_event
				WHERE type = 'search' AND results = 0 AND query IS NOT NULL
				  AND created_at >= CURRENT_TIMESTAMP - make_interval(hours => ?)
				GROUP BY query ORDER BY searches DESC, query LIMIT 20
				""", (rs, n) -> Map.of("query", rs.getString(1), "searches", rs.getLong(2)), hours));
		return out;
	}

	private static String camel(String snake) {
		StringBuilder sb = new StringBuilder();
		boolean up = false;
		for (char c : snake.toCharArray()) {
			if (c == '_') {
				up = true;
			} else {
				sb.append(up ? Character.toUpperCase(c) : c);
				up = false;
			}
		}
		return sb.toString();
	}

	private static String truncate(String s, int max) {
		return s == null || s.length() <= max ? s : s.substring(0, max);
	}
}

package com.shopkart.product.search.suggest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.shopkart.product.search.understanding.TextNormaliser;

/**
 * Counts what shoppers search for, for the search box's popular searches.
 *
 * <p>Counted in memory and written in one batch every few seconds: a search
 * must not wait on an UPSERT, and fifty searches for "iphone" become one row
 * update. A crash loses at most one interval of counts, which popularity does
 * not notice.
 *
 * <p>Never recorded: anything that looks like personal data - an email
 * address, a phone or card number - since a popular query is shown to every
 * shopper.
 */
@Component
public class SearchQueryLog {

	private static final Logger log = LoggerFactory.getLogger(SearchQueryLog.class);

	static final int MAX_LENGTH = 60;
	private static final Pattern PERSONAL = Pattern.compile("@|\\d{6,}|\\d{3}[ -]\\d{3}[ -]\\d{3,}");

	private record Pending(AtomicLong searches, AtomicLong lastResults) {
	}

	private final JdbcTemplate jdbc;
	private final Map<String, Pending> pending = new ConcurrentHashMap<>();

	public SearchQueryLog(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Records one search; cheap, never touches the database. */
	public void record(String rawQuery, long results) {
		String q = TextNormaliser.normalise(rawQuery);
		if (q.isEmpty() || q.length() > MAX_LENGTH || PERSONAL.matcher(q).find()) {
			return;
		}
		Pending p = pending.computeIfAbsent(q, k -> new Pending(new AtomicLong(), new AtomicLong()));
		p.searches().incrementAndGet();
		p.lastResults().set(results);
	}

	@Scheduled(fixedDelayString = "${app.search.query-log-flush-ms:5000}")
	public void flush() {
		if (pending.isEmpty()) {
			return;
		}
		List<Object[]> rows = new ArrayList<>();
		for (String q : new ArrayList<>(pending.keySet())) {
			Pending p = pending.remove(q);
			if (p != null) {
				rows.add(new Object[] { q, p.searches().get(), p.lastResults().get() });
			}
		}
		try {
			jdbc.batchUpdate("""
					INSERT INTO search_query_stat (query, searches, last_results, last_seen)
					VALUES (?, ?, ?, CURRENT_TIMESTAMP)
					ON CONFLICT (query) DO UPDATE SET
					    searches = search_query_stat.searches + EXCLUDED.searches,
					    last_results = EXCLUDED.last_results,
					    last_seen = EXCLUDED.last_seen
					""", rows);
		} catch (RuntimeException e) {
			log.warn("Could not write {} search counts: {}", rows.size(), e.getMessage());
		}
	}
}

package com.shopkart.product.search.ranking;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rebuilds the ranking features in {@code product_signal}, and the sales they
 * are partly made of in {@code product_sales}.
 *
 * <p>Every feature is scaled to 0..1, so a weight in SearchProperties means the
 * same thing for each:
 * <ul>
 * <li><b>sales</b>: units sold in the last 30 days, on a log scale against the
 * best seller - selling ten times as much is not ten times as relevant.</li>
 * <li><b>rating</b>: a Bayesian average, the product's ratings plus ten
 * imaginary 3.5-star ones, over five. A single 5-star review does not outrank
 * four hundred reviews averaging 4.6.</li>
 * <li><b>in stock</b>: 1 or 0.</li>
 * </ul>
 *
 * <p>Sales come from Product's own stock reservations rather than a new feed
 * from Order: Order already reserves stock here for every order and releases it
 * when the order does not go ahead (see schema.sql), so a reservation still
 * held after the unpaid-order expiry is a sale.
 */
@Service
public class ProductSignalService {

	private static final Logger log = LoggerFactory.getLogger(ProductSignalService.class);

	/** Prior for the rating average: as if every product had this many reviews of this many stars. */
	static final int PRIOR_REVIEWS = 10;
	static final double PRIOR_STARS = 3.5;

	private final JdbcTemplate jdbc;
	private final Duration unpaidExpiry;

	public ProductSignalService(JdbcTemplate jdbc,
			@Value("${app.search.sales-count-after:PT30M}") Duration unpaidExpiry) {
		this.jdbc = jdbc;
		this.unpaidExpiry = unpaidExpiry;
	}

	@Scheduled(fixedDelayString = "${app.search.signal-refresh-ms:900000}",
			initialDelayString = "${app.search.signal-refresh-initial-ms:60000}")
	public void scheduledRefresh() {
		try {
			refresh();
		} catch (RuntimeException e) {
			log.warn("Product signal refresh failed, keeping the previous signals: {}", e.getMessage());
		}
	}

	@Transactional
	public void refresh() {
		long start = System.currentTimeMillis();
		jdbc.update("DELETE FROM product_sales WHERE day >= CURRENT_DATE - 90");
		int salesRows = jdbc.update("""
				INSERT INTO product_sales (product_id, day, units)
				SELECT (line->>'productId')::integer, r.created_at::date, sum((line->>'quantity')::integer)
				FROM stock_reservation r, jsonb_array_elements(r.items) AS line
				WHERE r.status = 'RESERVED'
				  AND r.created_at >= CURRENT_DATE - 90
				  AND r.created_at <= CURRENT_TIMESTAMP - make_interval(secs => ?)
				GROUP BY 1, 2
				""", unpaidExpiry.toSeconds());
		int signals = jdbc.update("""
				INSERT INTO product_signal (product_id, sales_score, rating_score, in_stock, refreshed_at)
				SELECT p.product_id,
				       CASE WHEN best.units > 0 THEN ln(1 + coalesce(s.units, 0)) / ln(1 + best.units) ELSE 0 END,
				       (coalesce(p.rating, 0) * coalesce(p.rating_count, 0) + ? * ?)
				           / (coalesce(p.rating_count, 0) + ?) / 5.0,
				       CASE WHEN p.quantity > 0 THEN 1 ELSE 0 END,
				       CURRENT_TIMESTAMP
				FROM product p
				LEFT JOIN (SELECT product_id, sum(units) AS units FROM product_sales
				           WHERE day >= CURRENT_DATE - 30 GROUP BY product_id) s ON s.product_id = p.product_id
				CROSS JOIN (SELECT coalesce(max(units), 0) AS units
				            FROM (SELECT sum(units) AS units FROM product_sales
				                  WHERE day >= CURRENT_DATE - 30 GROUP BY product_id) t) best
				ON CONFLICT (product_id) DO UPDATE SET
				    sales_score = EXCLUDED.sales_score, rating_score = EXCLUDED.rating_score,
				    in_stock = EXCLUDED.in_stock, refreshed_at = EXCLUDED.refreshed_at
				""", PRIOR_STARS, PRIOR_REVIEWS, PRIOR_REVIEWS);
		log.info("Product signals refreshed: {} products, {} product-days of sales, in {} ms", signals, salesRows,
				System.currentTimeMillis() - start);
	}
}

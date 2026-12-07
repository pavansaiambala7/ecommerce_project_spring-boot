package com.shopkart.product.search.ranking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.product.ai.CatalogueSearchService;
import com.shopkart.product.ai.EmbeddingService;
import com.shopkart.product.dto.CatalogueQuery;
import com.shopkart.product.dto.ProductResponse;
import com.shopkart.product.search.SearchProperties;
import com.shopkart.product.search.understanding.QueryUnderstanding;
import com.shopkart.support.PostgresTestBase;

/** Ranking features: what counts as a sale, how ratings are scaled, and how the weights reorder results. */
@SpringBootTest
@ActiveProfiles("test")
class ProductSignalIntegrationTest extends PostgresTestBase {

	private static final int MOBILES = 22;

	/** Field injection: a mock has no constructor equivalent. */
	@MockBean
	EmbeddingService embeddingService;

	private final ProductSignalService signals;
	private final CatalogueSearchService search;
	private final QueryUnderstanding understanding;
	private final SearchProperties settings;
	private final JdbcTemplate jdbc;

	ProductSignalIntegrationTest(ProductSignalService signals, CatalogueSearchService search,
			QueryUnderstanding understanding, SearchProperties settings, JdbcTemplate jdbc) {
		this.signals = signals;
		this.search = search;
		this.understanding = understanding;
		this.settings = settings;
		this.jdbc = jdbc;
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM stock_reservation WHERE reservation_id >= 990000");
		jdbc.update("DELETE FROM product WHERE external_id LIKE 'sig-%'");
		jdbc.update("DELETE FROM product_sales");
		// The configured values (application.properties), for the next test class.
		settings.setRatingWeight(0.1);
		settings.setStockWeight(0.1);
		settings.setSalesWeight(0);
		settings.setRelevanceWeight(1.0);
		settings.setTrigramWeight(1.0);
	}

	@Test
	void onlyReservationsThatBecameOrdersCountAsSales() {
		int sold = insert("sig-1", "Qubiton Phone A", 4.0, 10, 5);
		int other = insert("sig-2", "Qubiton Phone B", 4.0, 10, 5);
		reservation(990001, "RESERVED", "2 days", sold, 3);
		reservation(990002, "RELEASED", "2 days", other, 50); // cancelled
		reservation(990003, "RESERVED", "5 minutes", other, 50); // unpaid, may still expire

		signals.refresh();

		assertEquals(1.0, salesScore(sold), 1e-6, "the best seller scores 1");
		assertEquals(0.0, salesScore(other), 1e-6, "a cancelled order and an open cart are not sales");
	}

	@Test
	void oneFiveStarReviewDoesNotBeatHundredsOfGoodOnes() {
		int single = insert("sig-3", "Qubiton Phone C", 5.0, 1, 5);
		int many = insert("sig-4", "Qubiton Phone D", 4.6, 400, 5);
		int none = insert("sig-5", "Qubiton Phone E", 0.0, 0, 0);

		signals.refresh();

		assertTrue(ratingScore(many) > ratingScore(single));
		assertEquals(3.5 / 5, ratingScore(none), 1e-6, "no reviews: the prior alone");
		assertEquals(0.0, jdbc.queryForObject("SELECT in_stock FROM product_signal WHERE product_id = ?",
				Double.class, none), 1e-6);
	}

	@Test
	void aRatingWeightReordersEquallyGoodMatches() {
		// No vectors here: the keyword and trigram lists rank the two the same
		// way, the lower id first, so on relevance alone "Low" wins.
		when(embeddingService.embedQuery(anyString())).thenThrow(new IllegalStateException("keyword only"));
		settings.setTrigramWeight(1.0);
		settings.setRatingWeight(0);
		settings.setStockWeight(0);
		insert("sig-6", "Qubiton Speaker Low", 2.0, 300, 5);
		insert("sig-7", "Qubiton Speaker High", 4.8, 300, 5);
		understanding.refresh();
		signals.refresh();
		assertEquals("Qubiton Speaker Low", search("qubiton speaker").get(0));

		settings.setRatingWeight(0.5);

		assertEquals("Qubiton Speaker High", search("qubiton speaker").get(0));
	}

	@Test
	void relevanceCannotBeOutvoted() {
		assertThrows(IllegalArgumentException.class, () -> settings.setRelevanceWeight(0.4));
	}

	private List<String> search(String text) {
		CatalogueQuery q = new CatalogueQuery();
		q.setQ(text);
		q.setSize(10);
		return search.search(q).items().stream().map(ProductResponse::getName).toList();
	}

	private double salesScore(int id) {
		return jdbc.queryForObject("SELECT sales_score FROM product_signal WHERE product_id = ?", Double.class, id);
	}

	private double ratingScore(int id) {
		return jdbc.queryForObject("SELECT rating_score FROM product_signal WHERE product_id = ?", Double.class, id);
	}

	private int insert(String externalId, String name, double rating, int ratingCount, int quantity) {
		return jdbc.queryForObject("""
				INSERT INTO product (external_id, name, category_id, price, quantity, weight, rating, rating_count)
				VALUES (?, ?, ?, 999, ?, 100, ?, ?) RETURNING product_id""", Integer.class,
				externalId, name, MOBILES, quantity, BigDecimal.valueOf(rating), ratingCount);
	}

	private void reservation(int id, String status, String age, int productId, int quantity) {
		jdbc.update("""
				INSERT INTO stock_reservation (reservation_id, status, items, created_at)
				VALUES (?, ?, CAST(? AS jsonb), CURRENT_TIMESTAMP - CAST(? AS interval))""",
				id, status, "[{\"productId\":" + productId + ",\"quantity\":" + quantity + "}]", age);
	}
}

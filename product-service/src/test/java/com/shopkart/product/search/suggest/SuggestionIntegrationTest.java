package com.shopkart.product.search.suggest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.product.catalogue.SuggestionService;
import com.shopkart.product.dto.SuggestionResponse;
import com.shopkart.support.PostgresTestBase;

/** The search box's suggestions: popular searches, department context, and what is never offered. */
@SpringBootTest
@ActiveProfiles("test")
class SuggestionIntegrationTest extends PostgresTestBase {

	private static final int MOBILES = 22;
	private static final int LAPTOPS = 30;

	private final SuggestionService suggestions;
	private final SearchQueryLog queryLog;
	private final JdbcTemplate jdbc;

	SuggestionIntegrationTest(SuggestionService suggestions, SearchQueryLog queryLog, JdbcTemplate jdbc) {
		this.suggestions = suggestions;
		this.queryLog = queryLog;
		this.jdbc = jdbc;
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM search_query_stat");
		jdbc.update("DELETE FROM product WHERE external_id LIKE 'sug-%'");
		suggestions.refresh();
	}

	@Test
	void aQuerySearchedOftenEnoughIsOfferedToEveryone() {
		for (int i = 0; i < 5; i++) {
			queryLog.record("Wombat Juicer", 12);
		}
		queryLog.record("wombat jacket", 3); // once: one person's search stays private
		queryLog.flush();

		List<SuggestionResponse> offered = suggestions.suggest("wom", 8);

		assertEquals("wombat juicer", offered.get(0).text());
		assertEquals("popular", offered.get(0).kind());
		assertTrue(texts(offered).stream().noneMatch("wombat jacket"::equals));
	}

	@Test
	void aPopularQueryThatFindsNothingIsNotOffered() {
		for (int i = 0; i < 10; i++) {
			queryLog.record("wombat helicopter", 0);
		}
		queryLog.flush();

		assertFalse(texts(suggestions.suggest("wombat", 8)).contains("wombat helicopter"));
	}

	@Test
	void personalDataIsNeverCounted() {
		for (int i = 0; i < 10; i++) {
			queryLog.record("someone@example.com", 1);
			queryLog.record("9876543210", 1);
		}
		queryLog.flush();

		assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM search_query_stat", Integer.class));
	}

	@Test
	void theDepartmentBeingBrowsedRanksItsOwnWordsFirst() {
		// "zaphyr" in laptops, "zaphon" in more phones: by hits alone the phone word leads.
		insert("sug-1", "Zaphyr Ultrabook 14", LAPTOPS);
		insert("sug-2", "Zaphon Phone A", MOBILES);
		insert("sug-3", "Zaphon Phone B", MOBILES);
		suggestions.refresh();

		assertEquals("zaphon", suggestions.suggest("zaph", 8).get(0).text());
		assertEquals("zaphyr", suggestions.suggest("zaph", 8, LAPTOPS).get(0).text());
	}

	private static List<String> texts(List<SuggestionResponse> list) {
		return list.stream().map(SuggestionResponse::text).toList();
	}

	private void insert(String externalId, String name, int categoryId) {
		jdbc.update("""
				INSERT INTO product (external_id, name, category_id, price, quantity, weight, rating_count)
				VALUES (?, ?, ?, ?, 5, 100, 0)""", externalId, name, categoryId, BigDecimal.TEN);
	}
}

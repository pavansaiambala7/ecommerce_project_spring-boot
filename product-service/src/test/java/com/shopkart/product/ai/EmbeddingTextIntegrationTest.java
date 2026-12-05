package com.shopkart.product.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.support.PostgresTestBase;

/**
 * What a product is embedded as. Reads the text the embedding job would send,
 * without calling any model.
 */
@SpringBootTest
@ActiveProfiles("test")
class EmbeddingTextIntegrationTest extends PostgresTestBase {

	private final EmbeddingService embeddingService;
	private final JdbcTemplate jdbc;

	EmbeddingTextIntegrationTest(EmbeddingService embeddingService, JdbcTemplate jdbc) {
		this.embeddingService = embeddingService;
		this.jdbc = jdbc;
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM product WHERE external_id = 'text-1'");
	}

	/**
	 * Price, weight and stock change without the product changing: a vector built
	 * from them goes stale on every price edit, and "4999" or "Out of stock" in
	 * the text pulls products together that have nothing else in common.
	 */
	@Test
	void theEmbeddedTextIsNameBrandCategoryAndDescriptionOnly() {
		Integer id = jdbc.queryForObject("""
				INSERT INTO product (external_id, name, description, brand, category_id, price, quantity, weight,
				                     rating_count)
				VALUES ('text-1', 'Hawkins Pressure Cooker 3L', 'Stainless steel, induction base', 'Hawkins', 19,
				        4999, 0, 3210, 0) RETURNING product_id""", Integer.class);

		List<EmbeddingService.Row> rows = embeddingService.nextBatch(id - 1, false, 1);

		assertEquals(1, rows.size());
		String text = rows.get(0).text();
		assertTrue(text.contains("Hawkins Pressure Cooker 3L"));
		assertTrue(text.contains("Home & Kitchen"));
		assertTrue(text.contains("induction base"));
		assertFalse(text.contains("4999"), text);
		assertFalse(text.contains("3210"), text);
		assertFalse(text.toLowerCase().contains("stock"), text);
		assertFalse(text.toLowerCase().contains("price"), text);
	}
}

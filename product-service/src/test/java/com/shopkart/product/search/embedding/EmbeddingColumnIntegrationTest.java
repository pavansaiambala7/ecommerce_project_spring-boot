package com.shopkart.product.search.embedding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.support.PostgresTestBase;

/**
 * Vectors from one model are never searched with another's queries, even when
 * both models produce vectors of the same width.
 */
@SpringBootTest
@ActiveProfiles("test")
class EmbeddingColumnIntegrationTest extends PostgresTestBase {

	private final EmbeddingColumn column;
	private final SearchEmbedder embedder;
	private final JdbcTemplate jdbc;

	EmbeddingColumnIntegrationTest(EmbeddingColumn column, SearchEmbedder embedder, JdbcTemplate jdbc) {
		this.column = column;
		this.embedder = embedder;
		this.jdbc = jdbc;
	}

	@AfterEach
	void restore() {
		jdbc.update("DELETE FROM product WHERE external_id = 'column-1'");
		column.ensureModel(embedder.name(), embedder.dimension());
	}

	private Integer productWithAVector() {
		return jdbc.queryForObject("""
				INSERT INTO product (external_id, name, price, quantity, rating_count, embedding)
				VALUES ('column-1', 'Steel bottle', 499, 5, 0, array_fill(0.1, ARRAY[384])::vector)
				RETURNING product_id""", Integer.class);
	}

	private boolean hasVector(int id) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT embedding IS NOT NULL FROM product WHERE product_id = ?", Boolean.class, id));
	}

	@Test
	void theSameModelKeepsItsVectors() {
		int id = productWithAVector();

		assertFalse(column.ensureModel(embedder.name(), embedder.dimension()));
		assertTrue(hasVector(id));
	}

	@Test
	void anotherModelOfTheSameWidthClearsThem() {
		int id = productWithAVector();

		assertTrue(column.ensureModel("another-384-model", 384));

		assertFalse(hasVector(id), "a bge vector compared with an e5 query is noise, not a match");
		assertEquals("vector(384)", jdbc.queryForObject("""
				SELECT format_type(atttypid, atttypmod) FROM pg_attribute
				WHERE attrelid = 'product'::regclass AND attname = 'embedding'""", String.class));
		// Recorded, so the next start with that model keeps what the job embeds.
		assertFalse(column.ensureModel("another-384-model", 384));
	}

	@Test
	void anUnrecordedModelIsNotTrusted() {
		int id = productWithAVector();
		jdbc.execute("COMMENT ON COLUMN product.embedding IS NULL");

		assertTrue(column.ensureModel(embedder.name(), embedder.dimension()));

		assertFalse(hasVector(id));
		assertNull(jdbc.queryForObject("SELECT embedding FROM product WHERE product_id = ?", Object.class, id));
	}
}

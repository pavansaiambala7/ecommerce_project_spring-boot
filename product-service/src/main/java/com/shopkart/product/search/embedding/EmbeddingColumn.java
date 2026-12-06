package com.shopkart.product.search.embedding;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Keeps {@code product.embedding} holding vectors of the configured model.
 *
 * <p>Two things can be wrong at startup. The width: schema.sql declares the
 * column for a new database, but an existing one keeps whatever width it was
 * created with - 768 from the Gemini era - and {@code CREATE TABLE IF NOT
 * EXISTS} never revisits it. And the model: bge-small and multilingual-e5-small
 * both produce 384 floats, so a width check alone would let e5 queries be
 * compared with bge vectors, which is meaningless and returns nonsense
 * without failing. The model that wrote the vectors is therefore recorded as
 * the column's comment, which schema.sql never touches.
 *
 * <p>A plain ALTER in schema.sql would run on every start and rewrite every
 * row each time, so the check lives here and changes the column only when it
 * is wrong. Vectors from another model are emptied, not converted; the
 * embedding job then rebuilds every vector, and search runs keyword-only
 * until it has.
 */
@Component
@Order(0)
public class EmbeddingColumn implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(EmbeddingColumn.class);

	private static final String MODEL_PREFIX = "model=";

	private final JdbcTemplate jdbc;
	private final SearchEmbedder embedder;

	public EmbeddingColumn(JdbcTemplate jdbc, SearchEmbedder embedder) {
		this.jdbc = jdbc;
		this.embedder = embedder;
	}

	@Override
	public void run(ApplicationArguments args) {
		ensureModel(embedder.name(), embedder.dimension());
	}

	/** @return true when the stored vectors had to be thrown away */
	public boolean ensureModel(String model, int dimension) {
		boolean resized = ensureDimension(dimension);
		String comment = jdbc.queryForObject(
				"SELECT col_description('product'::regclass, attnum) FROM pg_attribute "
						+ "WHERE attrelid = 'product'::regclass AND attname = 'embedding'",
				String.class);
		String wanted = MODEL_PREFIX + model;
		if (wanted.equals(comment)) {
			return resized;
		}
		if (!resized) {
			// Unknown or different model: none of these vectors can be trusted.
			int cleared = jdbc.update("UPDATE product SET embedding = NULL WHERE embedding IS NOT NULL");
			if (cleared > 0) {
				log.warn("product.embedding holds vectors from {}, the search model is {}: cleared {} vectors",
						comment == null ? "an unrecorded model" : comment.substring(MODEL_PREFIX.length()), model,
						cleared);
			}
		}
		// The model name is ours, not user input, but a quote would still break the statement.
		jdbc.execute("COMMENT ON COLUMN product.embedding IS '" + wanted.replace("'", "''") + "'");
		return true;
	}

	/** @return true when the column had to change */
	public boolean ensureDimension(int dimension) {
		String type = jdbc.queryForObject("""
				SELECT format_type(atttypid, atttypmod) FROM pg_attribute
				WHERE attrelid = 'product'::regclass AND attname = 'embedding'""", String.class);
		String wanted = "vector(" + dimension + ")";
		if (wanted.equals(type)) {
			return false;
		}
		log.warn("product.embedding is {}, the search model produces {}: clearing every vector and resizing",
				type, wanted);
		jdbc.execute("DROP INDEX IF EXISTS idx_product_embedding_hnsw");
		jdbc.execute("ALTER TABLE product ALTER COLUMN embedding TYPE " + wanted + " USING NULL");
		jdbc.execute("""
				CREATE INDEX IF NOT EXISTS idx_product_embedding_hnsw ON product
				USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 128)""");
		return true;
	}
}

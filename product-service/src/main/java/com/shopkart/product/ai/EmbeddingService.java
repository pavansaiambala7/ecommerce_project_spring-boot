package com.shopkart.product.ai;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.shopkart.product.model.Product;
import com.shopkart.product.search.embedding.SearchEmbedder;


/**
 * Keeps {@code product.embedding} in step with the catalogue.
 *
 * <p>Vectors live on the product row rather than in a side table. That is what
 * lets a search filter by price or category and still rank by vector distance
 * in one statement, and it removes the follow-up query per hit that the old
 * store-based lookup needed.
 *
 * <p>The model runs in this process ({@link SearchEmbedder}): no network call,
 * no key, no quota. Work is still batched - one {@code embedDocuments} call per
 * batch spreads the texts across every CPU core - and still resumable:
 * {@link #embedMissing()} only touches rows with no vector, so a run stopped
 * by a restart continues where it left off.
 */
@Service
public class EmbeddingService {

	private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

	/**
	 * Texts per embedding call: enough to keep every core busy for the length
	 * of a call, small enough that stopping the job waits only for one batch.
	 */
	static final int BATCH_SIZE = 256;

	private final SearchEmbedder embedder;
	private final JdbcTemplate jdbc;

	public EmbeddingService(SearchEmbedder embedder, JdbcTemplate jdbc) {
		this.embedder = embedder;
		this.jdbc = jdbc;
	}

	/**
	 * A product's identity and the text that represents it for embedding.
	 * Package-private so tests can drive the batching logic directly.
	 */
	record Row(int id, String text) {
	}

	/**
	 * Embeds every product that has no vector yet.
	 *
	 * @return how many products were embedded
	 */
	public int embedMissing() {
		return embed("SELECT p.product_id, p.name, p.description, p.brand, c.name AS category_name FROM product p "
				+ "LEFT JOIN category c ON c.category_id = p.category_id "
				+ "WHERE p.embedding IS NULL");
	}

	/**
	 * Re-embeds the entire catalogue, including products that already have a
	 * vector. Needed after changing the embedding model or the text template,
	 * since vectors from different models are not comparable.
	 */
	public int reindexAll() {
		return embed("SELECT p.product_id, p.name, p.description, p.brand, c.name AS category_name FROM product p "
				+ "LEFT JOIN category c ON c.category_id = p.category_id");
	}

	private int embed(String selectSql) {
		List<Row> rows = jdbc.query(selectSql, (rs, n) -> new Row(
				rs.getInt("product_id"),
				productText(rs.getString("name"), rs.getString("brand"),
						rs.getString("category_name"), rs.getString("description"))));

		if (rows.isEmpty()) {
			log.info("No products need embedding");
			return 0;
		}

		int embedded = 0;
		for (int start = 0; start < rows.size(); start += BATCH_SIZE) {
			List<Row> batch = rows.subList(start, Math.min(start + BATCH_SIZE, rows.size()));
			try {
				embedded += embedBatch(batch);
			} catch (Exception e) {
				// One bad batch must not abandon the rest. Because this only
				// ever writes vectors for rows it successfully embedded, a
				// later run picks up whatever this one missed.
				log.error("Batch starting at offset {} failed ({} products skipped)", start, batch.size(), e);
			}
		}

		log.info("Embedded {}/{} products", embedded, rows.size());
		return embedded;
	}

	/**
	 * The next batch of products after {@code afterId}, in id order.
	 *
	 * <p>Keyset pagination rather than "the first N with no vector": a batch that
	 * keeps failing would otherwise be selected again forever, and a background
	 * job would never get past it.
	 */
	List<Row> nextBatch(int afterId, boolean onlyMissing, int limit) {
		return jdbc.query("SELECT p.product_id, p.name, p.description, p.brand, c.name AS category_name FROM product p "
				+ "LEFT JOIN category c ON c.category_id = p.category_id "
				+ "WHERE p.product_id > ? " + (onlyMissing ? "AND p.embedding IS NULL " : "")
				+ "ORDER BY p.product_id LIMIT ?",
				(rs, n) -> new Row(
						rs.getInt("product_id"),
						productText(rs.getString("name"), rs.getString("brand"),
								rs.getString("category_name"), rs.getString("description"))),
				afterId, limit);
	}

	int embedBatch(List<Row> batch) {
		List<float[]> vectors = embedder.embedDocuments(batch.stream().map(Row::text).toList());

		List<Object[]> args = new ArrayList<>(batch.size());
		for (int i = 0; i < batch.size(); i++) {
			args.add(new Object[] { toVectorLiteral(vectors.get(i)), batch.get(i).id() });
		}

		// Cast in SQL rather than binding a vector type: the JDBC driver has no
		// mapping for pgvector, so the value travels as text.
		jdbc.batchUpdate("UPDATE product SET embedding = CAST(? AS vector) WHERE product_id = ?", args);
		return batch.size();
	}

	/** Embeds a search query (cached; see {@link com.shopkart.product.search.embedding.CachingSearchEmbedder}). */
	public float[] embedQuery(String text) {
		return embedder.embedQuery(text);
	}

	public String modelName() {
		return embedder.name();
	}

	/**
	 * Re-embeds one product after it is created or edited.
	 *
	 * <p>Reads the product back by id rather than from the entity it was given:
	 * this runs after the editing transaction committed, on another thread,
	 * where the entity is detached and its category a lazy proxy that can no
	 * longer load.
	 */
	public void embedProduct(Product product) {
		List<Row> rows = nextBatch(product.getId() - 1, false, 1);
		if (rows.isEmpty() || rows.get(0).id() != product.getId()) {
			return;
		}
		embedBatch(rows);
		log.debug("Embedded product id={}", product.getId());
	}

	/** How many products still have no vector. Surfaced by the reindex endpoint. */
	public int countMissing() {
		Integer missing = jdbc.queryForObject(
				"SELECT count(*) FROM product WHERE embedding IS NULL", Integer.class);
		return missing == null ? 0 : missing;
	}

	/**
	 * The text a product is embedded as: name, brand, category, description.
	 *
	 * <p>Products are never chunked. Chunking exists to fit documents that
	 * exceed a model's context window, and a product record is a few dozen
	 * tokens; splitting one across several vectors would scatter its identity
	 * so that no single vector represented the whole item.
	 *
	 * <p>Price, weight and stock are left out. They used to be in the text, so a
	 * price edit silently made the vector stale, and "Price: 4999. Out of stock."
	 * pulled together products whose only common ground was a number. Those are
	 * filters, and the search applies them as filters.
	 */
	static String productText(String name, String brand, String category, String description) {
		StringBuilder sb = new StringBuilder(256);
		sb.append(name == null ? "" : name);
		if (brand != null && !brand.isBlank()) {
			sb.append(". Brand: ").append(brand);
		}
		if (category != null && !category.isBlank()) {
			sb.append(". Category: ").append(category);
		}
		if (description != null && !description.isBlank()) {
			sb.append(". ").append(description);
		}
		return sb.toString();
	}

	private static String toVectorLiteral(float[] vector) {
		StringBuilder sb = new StringBuilder(vector.length * 8 + 2).append('[');
		for (int i = 0; i < vector.length; i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(vector[i]);
		}
		return sb.append(']').toString();
	}
}

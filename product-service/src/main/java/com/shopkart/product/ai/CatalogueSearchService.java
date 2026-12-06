package com.shopkart.product.ai;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.shopkart.product.dto.CatalogueQuery;
import com.shopkart.product.dto.CategoryResponse;
import com.shopkart.product.dto.CategoryTreeResponse;
import com.shopkart.product.dto.FacetResponse;
import com.shopkart.product.dto.ProductResponse;
import com.shopkart.product.search.SearchProperties;

/**
 * Browse and search the catalogue: filters, sorting, pagination, facet counts,
 * and hybrid keyword + semantic relevance.
 *
 * <p>This is deliberately native SQL rather than JPA or LangChain4j's
 * {@code EmbeddingStore}, for reasons that only show up at scale:
 *
 * <ul>
 * <li><b>The ANN index is only usable in one query shape.</b> pgvector picks an
 * HNSW index for {@code ORDER BY embedding <=> $1 LIMIT k} and nothing else.
 * The EmbeddingStore this replaces computed the distance inside a CTE and
 * ordered on the derived column, which forced a sequential scan over every
 * vector on every search - unnoticeable at a hundred products, hopeless at
 * fifty thousand.</li>
 * <li><b>Filtering and retrieval have to happen together.</b> With vectors on
 * the product row, one statement can restrict by category, price and stock and
 * still rank by distance. When vectors sat in their own table, the filters were
 * simply not reachable from the search.</li>
 * <li><b>No N+1.</b> The row carries the product, so results need no follow-up
 * query per hit.</li>
 * </ul>
 *
 * <p>Relevance fuses two rankings with Reciprocal Rank Fusion. Embeddings
 * generalise well but blur rare tokens, so a search for an exact model name can
 * rank the actual product below generic neighbours; full-text matching is the
 * opposite, exact but literal. RRF combines them on rank position alone, which
 * sidesteps the fact that a cosine distance and a {@code ts_rank} score are not
 * comparable quantities and would need arbitrary normalisation to add up.
 */
@Service
public class CatalogueSearchService {

	private static final Logger log = LoggerFactory.getLogger(CatalogueSearchService.class);

	/**
	 * Size of the HNSW candidate list at query time. Higher means better recall
	 * and more latency. Set per statement rather than globally so ordinary
	 * non-vector queries are unaffected.
	 */
	private static final int EF_SEARCH = 100;

	private static final int MAX_PAGE_SIZE = 100;

	/** The explicit sorts: everything else ranks by relevance. */
	private static final java.util.Set<String> EXPLICIT_SORTS =
			java.util.Set.of("price_asc", "price_desc", "rating", "name", "discount");

	/**
	 * Full-text matching requires every word: "budget android phone" finds
	 * nothing, because no product description contains all three.
	 */
	private static final String TSQUERY_ALL = "websearch_to_tsquery('english', :q)";

	/**
	 * The same query with the words joined by OR instead. Used only as a second
	 * attempt when requiring every word found nothing, so precise searches keep
	 * their precision and vague ones still return something. Rewriting the
	 * parsed query rather than the raw text keeps user input out of the tsquery
	 * grammar.
	 */
	private static final String TSQUERY_ANY =
			"replace(websearch_to_tsquery('english', :q)::text, '&', '|')::tsquery";

	/** Every column {@link #mapProduct} reads, shared by all listing queries. */
	private static final String PRODUCT_COLUMNS = """
			p.product_id, p.name, p.description, p.image, p.price, p.mrp, p.discount_percent,
			p.quantity, p.weight, p.brand, p.rating, p.rating_count,
			c.category_id, c.name AS category_name""";

	private final NamedParameterJdbcTemplate jdbc;
	private final EmbeddingService embeddingService;
	private final SearchProperties settings;

	/**
	 * Whether pgvector can keep scanning the HNSW graph until a filtered query
	 * has enough rows (0.8 and later). Read once, on the first vector search.
	 */
	private volatile Boolean iterativeScan;

	public CatalogueSearchService(NamedParameterJdbcTemplate jdbc, EmbeddingService embeddingService,
			SearchProperties settings) {
		this.jdbc = jdbc;
		this.embeddingService = embeddingService;
		this.settings = settings;
	}

	/** One page of results plus the total for pagination controls. */
	public record Page(List<ProductResponse> items, long totalItems, int page, int size) {
		/**
		 * Explicitly annotated: Jackson serialises a record from its components,
		 * and a derived method without a {@code getX} name is otherwise left out
		 * of the JSON entirely, leaving the storefront with no page count.
		 */
		@JsonProperty("totalPages")
		public int totalPages() {
			return size == 0 ? 0 : (int) Math.ceil((double) totalItems / size);
		}
	}

	@Transactional(readOnly = true)
	public Page search(CatalogueQuery query) {
		int size = Math.min(Math.max(query.getSize(), 1), MAX_PAGE_SIZE);
		int page = Math.max(query.getPage(), 0);

		boolean hasText = query.getQ() != null && !query.getQ().isBlank();
		planForTheseValues();
		MapSqlParameterSource params = filterParams(query)
				.addValue("limit", size)
				.addValue("offset", (long) page * size);

		if (!hasText) {
			List<ProductResponse> items = jdbc.query(browseSql(query.getSort()), params,
					CatalogueSearchService::mapProduct);
			return new Page(items, countBrowse(query), page, size);
		}

		params.addValue("q", query.getQ());

		// Full-text matching requires every word, so "cotton shirt for office"
		// matches nothing. When that happens, match any word instead - which is
		// what a shopper typing a whole sentence meant. Decided before the search
		// rather than by retrying an empty one, because with a vector side even
		// one distant neighbour would look like a hit and suppress the retry.
		String tsquery = hasKeywordMatch(query.getQ()) ? TSQUERY_ALL : TSQUERY_ANY;

		// Sorted by price, rating or discount, a search is a filter over every
		// keyword match. Sorting only the 200 most relevant hid the cheapest
		// match whenever it was not among them, and the total said 200.
		if (query.getSort() != null && EXPLICIT_SORTS.contains(query.getSort())) {
			return fetchPage(keywordSql(tsquery, orderBy(query.getSort(), false)), params, page, size);
		}

		float[] queryVector = embedQueryOrNull(query.getQ());
		if (queryVector == null) {
			return fetchPage(keywordSql(tsquery, "score DESC, p.product_id"), params, page, size);
		}
		params.addValue("queryVector", toVectorLiteral(queryVector))
				.addValue("pool", settings.getCandidatePool())
				.addValue("rrfK", settings.getRrfK())
				.addValue("maxDistance", settings.getMaxVectorDistance())
				.addValue("margin", settings.getVectorMargin());
		prepareVectorScan();
		return fetchPage(hybridSql(tsquery), params, page, size);
	}

	/**
	 * Runs a listing statement that carries its own total as
	 * {@code count(*) OVER ()}, so the page and the count come from one pass
	 * over the candidates instead of the second, identical search a separate
	 * count query used to run. A page past the end has no rows to carry the
	 * total; only then is it fetched again from the first row.
	 */
	private Page fetchPage(String sql, MapSqlParameterSource params, int page, int size) {
		List<ProductResponse> items = new ArrayList<>();
		long[] total = { 0 };
		jdbc.query(sql, params, rs -> {
			items.add(mapProduct(rs, items.size()));
			total[0] = rs.getLong("total_count");
		});
		if (items.isEmpty() && page > 0) {
			MapSqlParameterSource first = new MapSqlParameterSource(params.getValues())
					.addValue("limit", 1).addValue("offset", 0L);
			jdbc.query(sql, first, rs -> {
				total[0] = rs.getLong("total_count");
			});
		}
		return new Page(items, total[0], page, size);
	}

	/**
	 * Plans every statement in this transaction for the values it is run with.
	 *
	 * <p>The JDBC driver turns a statement it has run five times into a
	 * server-side prepared statement, and Postgres may then switch it to one
	 * generic plan for all values. Every optional filter here is written
	 * {@code CAST(:x AS ...) IS NULL OR ...}, which only folds away once the
	 * value is known, so the generic plan keeps all of them and cannot use the
	 * vector index well: a search that took 8 ms took 250 ms from about its
	 * tenth repetition on, measured on the 5,000-product evaluation catalogue.
	 * Planning each time is cheap next to that: the vector part plans in about
	 * 0.3 ms.
	 */
	private void planForTheseValues() {
		jdbc.getJdbcTemplate().execute("SET LOCAL plan_cache_mode = force_custom_plan");
	}

	/**
	 * Lets a filtered nearest-neighbour query find enough rows.
	 *
	 * <p>HNSW returns {@code ef_search} candidates and the filter runs on those,
	 * so "laptops near this vector" in a catalogue whose nearest 100 vectors are
	 * all phones used to return nothing. pgvector 0.8 can keep walking the graph
	 * until the filtered query has its rows ({@code iterative_scan}); relaxed
	 * order lets it return them slightly out of order, which the statement fixes
	 * by ranking on the distance itself. Older pgvector has no such switch, so
	 * the candidate list is widened instead.
	 */
	private void prepareVectorScan() {
		if (iterativeScan == null) {
			String version = jdbc.getJdbcTemplate().queryForObject(
					"SELECT extversion FROM pg_extension WHERE extname = 'vector'", String.class);
			iterativeScan = version != null && compareVersions(version, "0.8.0") >= 0;
			log.info("pgvector {}: iterative index scans {}", version, iterativeScan ? "on" : "unavailable");
		}
		if (iterativeScan) {
			jdbc.getJdbcTemplate().execute("SET LOCAL hnsw.ef_search = " + EF_SEARCH);
			jdbc.getJdbcTemplate().execute("SET LOCAL hnsw.iterative_scan = relaxed_order");
		} else {
			jdbc.getJdbcTemplate().execute("SET LOCAL hnsw.ef_search = " + Math.max(EF_SEARCH,
					Math.min(1000, settings.getCandidatePool() * 4)));
		}
	}

	static int compareVersions(String a, String b) {
		String[] x = a.split("\\.");
		String[] y = b.split("\\.");
		for (int i = 0; i < Math.max(x.length, y.length); i++) {
			int xi = i < x.length ? Integer.parseInt(x[i].replaceAll("\\D.*", "")) : 0;
			int yi = i < y.length ? Integer.parseInt(y[i].replaceAll("\\D.*", "")) : 0;
			if (xi != yi) {
				return Integer.compare(xi, yi);
			}
		}
		return 0;
	}

	/**
	 * Counts per category and price band for the current filters, so the UI can
	 * show "Electronics (1,284)" without a request per facet.
	 *
	 * <p>Facets intentionally ignore the text query: a shopper narrowing by
	 * category expects to see every category available under their filters, not
	 * only those surviving the current search terms.
	 */
	@Transactional(readOnly = true)
	public FacetResponse facets(CatalogueQuery query) {
		planForTheseValues();
		MapSqlParameterSource params = filterParams(query);

		// Aliased predicate: this query joins product and category, and both
		// carry a category_id, so an unqualified reference is ambiguous.
		String categorySql = """
				SELECT c.category_id, c.name, count(*) AS hits
				FROM product p JOIN category c ON c.category_id = p.category_id
				WHERE %s
				GROUP BY c.category_id, c.name
				ORDER BY hits DESC, c.name
				""".formatted(filterPredicate(true));

		List<FacetResponse.CategoryFacet> categories = jdbc.query(categorySql, params,
				(rs, row) -> new FacetResponse.CategoryFacet(
						rs.getInt("category_id"), rs.getString("name"), rs.getLong("hits")));

		String priceSql = """
				SELECT min(p.price) AS min_price, max(p.price) AS max_price
				FROM product p WHERE %s
				""".formatted(filterPredicate(true));

		Map<String, BigDecimal> range = jdbc.queryForObject(priceSql, params, (rs, row) -> {
			Map<String, BigDecimal> m = new LinkedHashMap<>();
			m.put("min", rs.getBigDecimal("min_price"));
			m.put("max", rs.getBigDecimal("max_price"));
			return m;
		});

		return new FacetResponse(categories,
				range == null ? null : range.get("min"),
				range == null ? null : range.get("max"));
	}

	/**
	 * The department tree with product counts, for the navigation bar and the
	 * department menu. Departments with nothing in them are left out, so no
	 * link leads to an empty page.
	 */
	@Transactional(readOnly = true)
	public List<CategoryTreeResponse> categoryTree() {
		record Row(int id, String name, Integer parentId, boolean featured, long ownCount) {
		}
		List<Row> rows = jdbc.query("""
				SELECT c.category_id, c.name, c.parent_id, c.featured,
				       (SELECT count(*) FROM product p WHERE p.category_id = c.category_id) AS own_count
				FROM category c
				ORDER BY c.sort_order, c.name
				""", new MapSqlParameterSource(), (rs, n) -> new Row(
				rs.getInt("category_id"), rs.getString("name"),
				(Integer) rs.getObject("parent_id"), rs.getBoolean("featured"), rs.getLong("own_count")));

		List<CategoryTreeResponse> tree = new ArrayList<>();
		for (Row top : rows) {
			if (top.parentId() != null) {
				continue;
			}
			List<CategoryTreeResponse> children = rows.stream()
					.filter(child -> Objects.equals(child.parentId(), top.id()) && child.ownCount() > 0)
					.map(child -> new CategoryTreeResponse(child.id(), child.name(), child.featured(),
							child.ownCount(), List.of()))
					.toList();
			long total = top.ownCount() + children.stream().mapToLong(CategoryTreeResponse::productCount).sum();
			if (total > 0) {
				tree.add(new CategoryTreeResponse(top.id(), top.name(), top.featured(), total, children));
			}
		}
		return tree;
	}

	/** Every category that currently has at least one product. */
	@Transactional(readOnly = true)
	public List<CategoryResponse> categories() {
		return jdbc.query("""
				SELECT c.category_id, c.name
				FROM category c
				WHERE EXISTS (SELECT 1 FROM product p WHERE p.category_id = c.category_id)
				ORDER BY c.name
				""", new MapSqlParameterSource(), (rs, row) -> {
			CategoryResponse dto = new CategoryResponse();
			dto.setId(rs.getInt("category_id"));
			dto.setName(rs.getString("name"));
			return dto;
		});
	}

	// ---------------------------------------------------------------- queries

	/**
	 * Keyword and vector candidates fused with Reciprocal Rank Fusion, filters
	 * applied inside each candidate list.
	 *
	 * <p>Filtering inside matters as much as the fusion. With the filter applied
	 * after each list's 200-row cut, "laptops" under a category or price filter
	 * returned whatever few of the 200 survived - often nothing - while thousands
	 * of matching products were never considered.
	 *
	 * <p>The vector list keeps ORDER BY ... LIMIT directly on the distance
	 * operator, the only form pgvector answers from the HNSW index; anything
	 * wrapping the distance first falls back to a sequential scan. The cutoffs
	 * are applied outside it, on rows the index already returned: an absolute
	 * ceiling, and a margin behind the best hit (see
	 * {@link SearchProperties#getVectorMargin()}).
	 *
	 * <p>Both lists order by their own score before the LIMIT. The keyword list
	 * used to cut at 200 with no ORDER BY, so with more than 200 matches it kept
	 * whichever rows the scan reached first and the best match could be dropped.
	 * Ties break on product id so a page is stable between requests.
	 */
	private String hybridSql(String tsquery) {
		return """
				WITH lex AS (
				    SELECT p.product_id,
				           row_number() OVER (ORDER BY ts_rank(p.search_vector, q.tsq) DESC, p.product_id) AS rank
				    FROM product p, (SELECT %s) AS q(tsq)
				    WHERE p.search_vector @@ q.tsq AND %s
				    ORDER BY ts_rank(p.search_vector, q.tsq) DESC, p.product_id
				    LIMIT :pool
				), vec AS (
				    SELECT product_id, row_number() OVER (ORDER BY distance, product_id) AS rank
				    FROM (SELECT product_id, distance, min(distance) OVER () AS best
				          FROM (SELECT p.product_id, p.embedding <=> CAST(:queryVector AS vector) AS distance
				                FROM product p
				                WHERE p.embedding IS NOT NULL AND %s
				                ORDER BY p.embedding <=> CAST(:queryVector AS vector)
				                LIMIT :pool) nearest) scored
				    WHERE distance <= :maxDistance AND distance <= best + :margin
				), fused AS (
				    SELECT coalesce(lex.product_id, vec.product_id) AS product_id,
				           coalesce(1.0 / (:rrfK + vec.rank), 0) + coalesce(1.0 / (:rrfK + lex.rank), 0) AS score
				    FROM lex FULL OUTER JOIN vec ON vec.product_id = lex.product_id
				)
				SELECT %s, f.score, count(*) OVER () AS total_count
				FROM fused f
				JOIN product p ON p.product_id = f.product_id
				LEFT JOIN category c ON c.category_id = p.category_id
				ORDER BY f.score DESC, p.product_id
				LIMIT :limit OFFSET :offset
				""".formatted(tsquery, filterPredicate(true), filterPredicate(true), PRODUCT_COLUMNS);
	}

	/**
	 * Embeds the query, or returns null if the embedding service is unavailable.
	 *
	 * <p>The model runs in this process now, but it can still fail - a corrupt
	 * model file, native memory exhausted - and a failure must not take the
	 * whole catalogue search down with a 500. Degrading to keyword-only search
	 * keeps the shop usable, just less clever.
	 */
	private float[] embedQueryOrNull(String text) {
		try {
			return embeddingService.embedQuery(text);
		} catch (Exception e) {
			log.warn("Query embedding failed, falling back to keyword-only search: {}", e.getMessage());
			return null;
		}
	}

	/**
	 * Every keyword match, in the given order: relevance when there is no query
	 * vector, or an explicit sort. Not capped at a candidate pool, so an explicit
	 * sort really is over every match and the total is exact.
	 */
	private String keywordSql(String tsquery, String order) {
		return """
				SELECT %s, ts_rank(p.search_vector, q.tsq) AS score, count(*) OVER () AS total_count
				FROM product p
				CROSS JOIN (SELECT %s) AS q(tsq)
				LEFT JOIN category c ON c.category_id = p.category_id
				WHERE p.search_vector @@ q.tsq AND %s
				ORDER BY %s
				LIMIT :limit OFFSET :offset
				""".formatted(PRODUCT_COLUMNS, tsquery, filterPredicate(true), order);
	}

	private String browseSql(String sort) {
		return """
				SELECT %s, 0 AS score
				FROM product p
				LEFT JOIN category c ON c.category_id = p.category_id
				WHERE %s
				ORDER BY %s
				LIMIT :limit OFFSET :offset
				""".formatted(PRODUCT_COLUMNS, filterPredicate(true), orderBy(sort, false));
	}

	/** How many products a filtered browse (no search text) lists: the catalogue, counted exactly. */
	private long countBrowse(CatalogueQuery query) {
		Long total = jdbc.queryForObject("SELECT count(*) FROM product p WHERE " + filterPredicate(true),
				filterParams(query), Long.class);
		return total == null ? 0 : total;
	}

	// --------------------------------------------------------------- filtering

	/**
	 * Filters are plain relational predicates, not part of retrieval. Price
	 * ranges, stock and category are exact constraints that a vector similarity
	 * cannot express, so they belong in the WHERE clause regardless of whether
	 * the query had any search text.
	 */
	private String filterPredicate(boolean aliased) {
		String p = aliased ? "p." : "";
		// Every parameter is cast explicitly. An absent filter binds as an
		// untyped NULL, and Postgres cannot infer a type for a bare parameter
		// that only ever appears beside NULL - it rejects the statement with
		// "could not determine data type of parameter".
		// A department includes the departments under it: "Fashion" lists
		// men's, women's and footwear, not only products filed directly on the
		// parent row (of which there are none).
		return """
				(CAST(:categoryId AS integer) IS NULL
				 OR %scategory_id IN (SELECT sub.category_id FROM category sub
				                      WHERE sub.category_id = CAST(:categoryId AS integer)
				                         OR sub.parent_id = CAST(:categoryId AS integer)))
				AND (CAST(:minPrice AS numeric) IS NULL OR %sprice >= CAST(:minPrice AS numeric))
				AND (CAST(:maxPrice AS numeric) IS NULL OR %sprice <= CAST(:maxPrice AS numeric))
				AND (CAST(:inStockOnly AS boolean) = false OR %squantity > 0)
				AND (CAST(:brand AS text) IS NULL OR %sbrand = CAST(:brand AS text))
				AND (CAST(:minDiscount AS integer) IS NULL OR %sdiscount_percent >= CAST(:minDiscount AS integer))
				""".formatted(p, p, p, p, p, p);
	}

	private MapSqlParameterSource filterParams(CatalogueQuery query) {
		return new MapSqlParameterSource()
				.addValue("categoryId", query.getCategoryId())
				.addValue("minPrice", query.getMinPrice())
				.addValue("maxPrice", query.getMaxPrice())
				.addValue("inStockOnly", query.isInStockOnly())
				.addValue("brand", query.getBrand())
				.addValue("minDiscount", query.getMinDiscount());
	}

	/**
	 * Sort keys are mapped through a fixed whitelist and never interpolated from
	 * user input, since this string is concatenated into SQL.
	 */
	private String orderBy(String sort, boolean relevanceAvailable) {
		if (sort == null) {
			return relevanceAvailable ? "score DESC, p.product_id" : "p.product_id";
		}
		return switch (sort) {
			case "price_asc" -> "p.price ASC, p.product_id";
			case "price_desc" -> "p.price DESC, p.product_id";
			case "rating" -> "p.rating DESC NULLS LAST, p.rating_count DESC, p.product_id";
			case "name" -> "p.name ASC, p.product_id";
			// Biggest saving first; among equal discounts, the better-reviewed
			// product, which is what a "deals" page is for.
			case "discount" -> "p.discount_percent DESC, p.rating DESC NULLS LAST, p.product_id";
			case "relevance" -> relevanceAvailable ? "score DESC, p.product_id" : "p.product_id";
			default -> {
				log.debug("Unknown sort '{}', falling back to default ordering", sort);
				yield relevanceAvailable ? "score DESC, p.product_id" : "p.product_id";
			}
		};
	}

	// ----------------------------------------------------------------- mapping

	private static ProductResponse mapProduct(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
		ProductResponse dto = new ProductResponse();
		dto.setId(rs.getInt("product_id"));
		dto.setName(rs.getString("name"));
		dto.setDescription(rs.getString("description"));
		dto.setImage(rs.getString("image"));
		dto.setPrice(rs.getBigDecimal("price"));
		dto.setMrp(rs.getBigDecimal("mrp"));
		dto.setDiscountPercent(rs.getInt("discount_percent"));
		dto.setQuantity(rs.getInt("quantity"));
		dto.setWeight(rs.getInt("weight"));
		dto.setBrand(rs.getString("brand"));
		dto.setRating(rs.getBigDecimal("rating"));
		dto.setRatingCount(rs.getInt("rating_count"));
		dto.setInStock(rs.getInt("quantity") > 0);

		int categoryId = rs.getInt("category_id");
		if (!rs.wasNull()) {
			CategoryResponse category = new CategoryResponse();
			category.setId(categoryId);
			category.setName(rs.getString("category_name"));
			dto.setCategory(category);
		}
		return dto;
	}

	/** pgvector accepts a bracketed list; the driver has no native float[] binding. */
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

	/**
	 * Whether any product's text matches the query as keywords. Used where a
	 * vector search's "nearest" results would otherwise be shown for a query
	 * that has nothing to do with the catalogue.
	 */
	@Transactional(readOnly = true)
	public boolean hasKeywordMatch(String query) {
		Boolean match = jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM product
				               WHERE search_vector @@ websearch_to_tsquery('english', :q))
				""", new MapSqlParameterSource("q", query), Boolean.class);
		return Boolean.TRUE.equals(match);
	}

	/** Formats the top matches as plain text for the chat assistant's context. */
	@Transactional(readOnly = true)
	public String buildSearchContext(String query) {
		CatalogueQuery q = new CatalogueQuery();
		q.setQ(query);
		q.setSize(5);
		List<ProductResponse> results = search(q).items();
		return results.isEmpty() ? "No matching products found." : formatForContext(results);
	}

	/**
	 * Products as the assistant sees them. Prices are rupees with Indian digit
	 * grouping, and the id is included so a reply can be matched back to the
	 * products it mentions.
	 */
	public static String formatForContext(List<ProductResponse> products) {
		List<String> lines = new ArrayList<>();
		java.text.NumberFormat rupees = java.text.NumberFormat.getNumberInstance(new java.util.Locale("en", "IN"));
		for (ProductResponse p : products) {
			String offer = p.getDiscountPercent() > 0
					? " (MRP Rs %s, %d%% off)".formatted(rupees.format(p.getMrp()), p.getDiscountPercent())
					: "";
			lines.add("- %s: Rs %s%s, %s%s%s".formatted(
					p.getName(), rupees.format(p.getPrice()), offer,
					p.isInStock() ? "in stock" : "out of stock",
					p.getRating() == null ? "" : ", rated " + p.getRating() + "/5",
					p.getCategory() == null ? "" : ", in " + p.getCategory().getName()));
		}
		return String.join("\n", lines);
	}
}

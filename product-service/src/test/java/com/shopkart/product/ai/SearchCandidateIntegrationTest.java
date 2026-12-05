package com.shopkart.product.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.product.dto.CatalogueQuery;
import com.shopkart.product.dto.ProductResponse;
import com.shopkart.product.model.Category;
import com.shopkart.product.model.Product;
import com.shopkart.product.service.productService;
import com.shopkart.support.PostgresTestBase;

/**
 * The candidate stage of search against real PostgreSQL and pgvector: what
 * enters the pool, in what order, and how it is counted.
 *
 * <p>Each test is one of the defects that made the candidate pool, not the
 * catalogue, decide what a shopper saw. They share a shape: more matches than
 * the pool holds, with the product that should win placed where a careless
 * pool would cut it - inserted last, so an unordered {@code LIMIT} drops it.
 */
@SpringBootTest(properties = { "app.search.vector-margin=0.05", "app.search.max-vector-distance=0.40" })
@ActiveProfiles("test")
class SearchCandidateIntegrationTest extends PostgresTestBase {

	private static final int MOBILES = 22;
	private static final int LAPTOPS = 30;

	/** Field injection: mocks and spies have no constructor equivalent. */
	@MockBean
	EmbeddingService embeddingService;

	@SpyBean
	NamedParameterJdbcTemplate namedJdbc;

	private final CatalogueSearchService search;
	private final productService products;
	private final JdbcTemplate jdbc;
	private int dimension;

	SearchCandidateIntegrationTest(CatalogueSearchService search, productService products, JdbcTemplate jdbc) {
		this.search = search;
		this.products = products;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void keywordOnlyUnlessATestSaysOtherwise() {
		when(embeddingService.embedQuery(anyString())).thenThrow(new IllegalStateException("no vectors here"));
		String type = jdbc.queryForObject("""
				SELECT format_type(atttypid, atttypmod) FROM pg_attribute
				WHERE attrelid = 'product'::regclass AND attname = 'embedding'""", String.class);
		dimension = Integer.parseInt(type.replaceAll("\\D", ""));
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM product WHERE external_id LIKE 'cand-%' OR name LIKE 'Candwidget%'");
		Mockito.reset(namedJdbc);
	}

	// ---------------------------------------------------------------- the bugs

	@Test
	void sortingByPriceConsidersEveryMatchNotJustTheCandidatePool() {
		for (int i = 0; i < 250; i++) {
			insert("cand-" + i, "Candwidget phone " + i, "", MOBILES, 1000 + i);
		}
		insert("cand-cheapest", "Candwidget phone cheapest", "", MOBILES, 5);

		CatalogueSearchService.Page page = search.search(query("candwidget", q -> q.setSort("price_asc")));

		assertEquals(251, page.totalItems(), "a price sort lists every match, not the best 200");
		assertEquals("Candwidget phone cheapest", page.items().get(0).getName());
	}

	@Test
	void filtersApplyBeforeTheKeywordCandidateCut() {
		for (int i = 0; i < 250; i++) {
			insert("cand-m" + i, "Candwidget phone " + i, "", MOBILES, 1000);
		}
		for (int i = 0; i < 5; i++) {
			insert("cand-l" + i, "Candwidget laptop " + i, "", LAPTOPS, 1000);
		}

		CatalogueSearchService.Page page = search.search(query("candwidget", q -> q.setCategoryId(LAPTOPS)));

		assertEquals(5, page.totalItems());
		assertTrue(page.items().stream().allMatch(p -> p.getName().contains("laptop")));
	}

	@Test
	void filtersApplyBeforeTheVectorCandidateCut() {
		// 250 phones sit right on the query vector; the 3 laptops are further
		// away but still close. A filter applied after a 200-row ANN scan sees
		// only phones and returns nothing.
		for (int i = 0; i < 250; i++) {
			insertWithVector("cand-vm" + i, "Gizmo " + i, MOBILES, near(0, 1, 0.01 + i * 0.0001));
		}
		for (int i = 0; i < 3; i++) {
			insertWithVector("cand-vl" + i, "Gadget " + i, LAPTOPS, near(0, 2, 0.30 + i * 0.01));
		}
		Mockito.reset(embeddingService);
		when(embeddingService.embedQuery(anyString())).thenReturn(axis(0));

		CatalogueSearchService.Page page = search.search(query("zzqnothingmatchesthis", q -> q.setCategoryId(LAPTOPS)));

		assertEquals(3, page.items().size(), "the laptops are found by vector search under a laptop filter");
	}

	@Test
	void aCreatedProductIsEmbeddedAfterItsTransactionCommits() {
		Product product = new Product();
		product.setName("Candwidget created");
		product.setPrice(BigDecimal.TEN);
		Category category = new Category();
		category.setId(MOBILES);
		product.setCategory(category);

		Product saved = products.addProduct(product);

		verify(embeddingService, timeout(5000)).embedProduct(Mockito.argThat(p -> p.getId() == saved.getId()));
	}

	@Test
	void anEditedProductIsEmbeddedAgain() {
		int id = insert("cand-edit", "Candwidget before", "", MOBILES, 100);
		Product changes = products.requireProduct(id);
		changes.setName("Candwidget after");

		products.updateProduct(id, changes);

		verify(embeddingService, timeout(5000)).embedProduct(Mockito.argThat(p -> p.getId() == id));
	}

	@Test
	void keywordCandidatesAreTheBestRankedNotTheFirstStored() {
		// 250 weak matches (the word only in the description) stored first; the
		// one product named for the query stored last.
		for (int i = 0; i < 250; i++) {
			insert("cand-w" + i, "Plain item " + i, "goes well with a candwidget", MOBILES, 100);
		}
		insert("cand-strong", "Candwidget Pro", "the candwidget itself", MOBILES, 100);
		// With a query vector, so the keyword list is the fused search's
		// 200-row candidate list rather than the uncapped keyword-only path.
		Mockito.reset(embeddingService);
		when(embeddingService.embedQuery(anyString())).thenReturn(axis(0));

		List<ProductResponse> items = search.search(query("candwidget", q -> { })).items();

		assertEquals("Candwidget Pro", items.get(0).getName());
	}

	@Test
	void theTotalComesFromTheSearchStatementNotASecondQuery() {
		for (int i = 0; i < 30; i++) {
			insert("cand-c" + i, "Candwidget " + i, "", MOBILES, 100);
		}
		Mockito.reset(namedJdbc);

		CatalogueSearchService.Page page = search.search(query("candwidget", q -> q.setSize(10)));

		assertEquals(30, page.totalItems());
		verify(namedJdbc, never()).queryForObject(contains("count("), any(SqlParameterSource.class), eq(Long.class));
	}

	@Test
	void vectorHitsFarBehindTheBestOneAreDropped() {
		// Nearest at about 0.10; a second within the 0.05 margin; a third far
		// behind - still under the absolute 0.40, which used to be the only test.
		insertWithVector("cand-d1", "Thing one", MOBILES, near(0, 1, 0.47));
		insertWithVector("cand-d2", "Thing two", MOBILES, near(0, 2, 0.55));
		insertWithVector("cand-d3", "Thing three", MOBILES, near(0, 3, 0.95));
		Mockito.reset(embeddingService);
		when(embeddingService.embedQuery(anyString())).thenReturn(axis(0));

		List<String> names = search.search(query("zzqnothingmatchesthis", q -> { })).items().stream()
				.map(ProductResponse::getName).toList();

		assertEquals(List.of("Thing one", "Thing two"), names);
	}

	// ---------------------------------------------------------------- fixtures

	private static CatalogueQuery query(String text, java.util.function.Consumer<CatalogueQuery> customise) {
		CatalogueQuery query = new CatalogueQuery();
		query.setQ(text);
		query.setSize(24);
		customise.accept(query);
		return query;
	}

	private int insert(String externalId, String name, String description, int categoryId, double price) {
		return jdbc.queryForObject("""
				INSERT INTO product (external_id, name, description, category_id, price, quantity, weight, rating_count)
				VALUES (?, ?, ?, ?, ?, 10, 100, 0) RETURNING product_id""", Integer.class,
				externalId, name, description, categoryId, BigDecimal.valueOf(price));
	}

	private void insertWithVector(String externalId, String name, int categoryId, float[] vector) {
		int id = insert(externalId, name, "", categoryId, 100);
		jdbc.update("UPDATE product SET embedding = CAST(? AS vector) WHERE product_id = ?", literal(vector), id);
	}

	private float[] axis(int i) {
		float[] v = new float[dimension];
		v[i] = 1;
		return v;
	}

	/**
	 * A unit vector mostly along {@code main} with {@code tilt} of {@code side}
	 * mixed in. Cosine distance to the {@code main} axis is 1 - 1/sqrt(1 + tilt^2):
	 * 0.47 gives about 0.10, 0.55 about 0.12, 0.95 about 0.27.
	 */
	private float[] near(int main, int side, double tilt) {
		float[] v = new float[dimension];
		double norm = Math.sqrt(1 + tilt * tilt);
		v[main] = (float) (1 / norm);
		v[side] = (float) (tilt / norm);
		return v;
	}

	private static String literal(float[] v) {
		List<String> parts = new ArrayList<>(v.length);
		for (float f : v) {
			parts.add(Float.toString(f));
		}
		return "[" + String.join(",", parts) + "]";
	}
}

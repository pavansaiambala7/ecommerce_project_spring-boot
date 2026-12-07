package com.shopkart.product.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.product.dto.CatalogueQuery;
import com.shopkart.product.dto.ProductResponse;
import com.shopkart.product.search.SearchProperties;
import com.shopkart.product.search.understanding.QueryUnderstanding;
import com.shopkart.support.PostgresTestBase;

/**
 * Search with query understanding, end to end against PostgreSQL: what the
 * shopper typed, what the catalogue holds, and what comes back. Keyword side
 * only - the vector side is tested in SearchCandidateIntegrationTest.
 */
@SpringBootTest
@ActiveProfiles("test")
class UnderstoodSearchIntegrationTest extends PostgresTestBase {

	private static final int MOBILES = 22;
	private static final int LAPTOPS = 30;
	private static final int FOOTWEAR = 27;

	/** Field injection: a mock has no constructor equivalent. */
	@MockBean
	EmbeddingService embeddingService;

	private final CatalogueSearchService search;
	private final QueryUnderstanding understanding;
	private final SearchProperties settings;
	private final JdbcTemplate jdbc;

	UnderstoodSearchIntegrationTest(CatalogueSearchService search, QueryUnderstanding understanding,
			SearchProperties settings, JdbcTemplate jdbc) {
		this.search = search;
		this.understanding = understanding;
		this.settings = settings;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void catalogue() {
		when(embeddingService.embedQuery(anyString())).thenThrow(new IllegalStateException("keyword only"));
		insert("und-1", "Zentrix Galaxy Phone 128GB", "Zentrix", "Android phone with a 6.5 inch screen", MOBILES, 9499);
		insert("und-2", "Zentrix Galaxy Phone Ultra 512GB", "Zentrix", "Flagship android phone", MOBILES, 89999);
		insert("und-3", "Corvo Comfort Sports Sandals (UK 9)", "Corvo", "Sandals for men with a rubber sole",
				FOOTWEAR, 1299);
		insert("und-4", "Corvo Black Running Shoes (UK 9)", "Corvo", "Running shoes for men", FOOTWEAR, 2999);
		insert("und-5", "Corvo White Running Shoes (UK 8)", "Corvo", "Running shoes for men", FOOTWEAR, 2799);
		insert("und-6", "Brixel Notebook Laptop 14", "Brixel", "Thin and light laptop", LAPTOPS, 45999);
		understanding.refresh();
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM product WHERE external_id LIKE 'und-%'");
		settings.setUnderstanding(true);
		settings.setTrigramWeight(1.0);
		settings.setSkipVectorForCodes(false);
		understanding.refresh();
	}

	@Test
	void aPriceInTheTextBecomesAFilterAndLeavesTheText() {
		CatalogueSearchService.Page page = search.search(query("zentrix phone under 10000", q -> { }));

		assertEquals(List.of("Zentrix Galaxy Phone 128GB"), names(page));
	}

	@Test
	void aPriceSetInTheUiWinsOverOneInTheText() {
		CatalogueSearchService.Page page = search.search(query("zentrix phone under 10000",
				q -> q.setMaxPrice(new BigDecimal("100000"))));

		assertEquals(2, page.totalItems());
	}

	@Test
	void aTypoIsCorrectedAndTheCorrectionIsReported() {
		CatalogueSearchService.Page page = search.search(query("zentrx galaxy", q -> { }));

		assertEquals("zentrix galaxy", page.correctedQuery());
		assertEquals(2, page.totalItems());
	}

	@Test
	void nothingCorrectedMeansNoCorrection() {
		assertNull(search.search(query("zentrix galaxy", q -> { })).correctedQuery());
	}

	@Test
	void aSynonymFindsWhatTheCatalogueCallsSomethingElse() {
		// "chappal" -> sandals ships in data.sql.
		CatalogueSearchService.Page page = search.search(query("corvo chappal", q -> { }));

		assertEquals(List.of("Corvo Comfort Sports Sandals (UK 9)"), names(page));
	}

	@Test
	void aColourNarrowsWhenSomethingHasIt() {
		CatalogueSearchService.Page page = search.search(query("black running shoes", q -> { }));

		assertEquals(List.of("Corvo Black Running Shoes (UK 9)"), names(page));
	}

	@Test
	void aColourNobodyHasDoesNotEmptyThePage() {
		CatalogueSearchService.Page page = search.search(query("purple running shoes", q -> { }));

		assertEquals(2, page.totalItems(), "no purple shoes: every running shoe rather than nothing");
	}

	@Test
	void aSizeNarrowsToProductsInThatSize() {
		CatalogueSearchService.Page page = search.search(query("running shoes size 8", q -> { }));

		assertEquals(List.of("Corvo White Running Shoes (UK 8)"), names(page));
	}

	@Test
	void aDepartmentNameAloneListsTheDepartment() {
		CatalogueSearchService.Page page = search.search(query("laptops under 50000", q -> { }));

		assertTrue(names(page).contains("Brixel Notebook Laptop 14"));
		assertTrue(page.items().stream().allMatch(p -> p.getCategory().getId() == LAPTOPS));
		assertTrue(page.items().stream().allMatch(p -> p.getPrice().compareTo(new BigDecimal("50000")) <= 0));
	}

	@Test
	void switchedOffTheTextIsSearchedAsTyped() {
		settings.setUnderstanding(false);

		CatalogueSearchService.Page page = search.search(query("zentrix phone under 10000", q -> { }));

		assertEquals(2, page.totalItems(), "the price is just words now, so the 89,999 phone is back");
		assertNull(page.correctedQuery());
	}

	@Test
	void theTrigramListFindsANameFromAFragment() {
		// "zentr" is two edits from "zentrix": too far for a five-letter word to
		// be corrected, and no product has the word. Only the name's trigrams match.
		settings.setTrigramWeight(0);
		assertEquals(0, search.search(query("zentr", q -> { })).totalItems());

		settings.setTrigramWeight(1.0);

		assertEquals(2, search.search(query("zentr", q -> { })).totalItems());
	}

	@Test
	void aQueryOfModelNumbersIsNotEmbeddedWhenTheSkipIsOn() {
		settings.setSkipVectorForCodes(true);

		search.search(query("128gb", q -> { }));

		verify(embeddingService, never()).embedQuery(anyString());
	}

	@Test
	void aQueryWithWordsIsEmbedded() {
		search.search(query("zentrix galaxy 128gb", q -> { }));

		verify(embeddingService).embedQuery(anyString());
	}

	private static List<String> names(CatalogueSearchService.Page page) {
		return page.items().stream().map(ProductResponse::getName).toList();
	}

	private static CatalogueQuery query(String text, Consumer<CatalogueQuery> customise) {
		CatalogueQuery query = new CatalogueQuery();
		query.setQ(text);
		query.setSize(24);
		customise.accept(query);
		return query;
	}

	private void insert(String externalId, String name, String brand, String description, int categoryId,
			double price) {
		jdbc.update("""
				INSERT INTO product (external_id, name, brand, description, category_id, price, quantity, weight,
				                     rating_count)
				VALUES (?, ?, ?, ?, ?, ?, 10, 100, 0)""", externalId, name, brand, description, categoryId,
				BigDecimal.valueOf(price));
	}
}

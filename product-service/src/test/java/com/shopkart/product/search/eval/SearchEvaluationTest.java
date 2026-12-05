package com.shopkart.product.search.eval;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.Mockito;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.shopkart.product.ai.CatalogueSearchService;
import com.shopkart.product.ai.EmbeddingJobService;
import com.shopkart.product.ai.EmbeddingService;
import com.shopkart.product.catalogue.CatalogueImportService;
import com.shopkart.product.dto.CatalogueQuery;
import com.shopkart.product.dto.ProductResponse;
import com.shopkart.support.PostgresTestBase;

/**
 * The search evaluation: quality on the 5,000-product judged catalogue, then
 * latency on all 50,000.
 *
 * <p>Tagged {@code eval} and excluded from the normal build; run it with
 * {@code ./mvnw -pl common,product-service verify -Peval}. Reports land in
 * {@code product-service/target/search-eval/}.
 *
 * <p>Variants are chosen with {@code -Dsearch.eval.variants=keyword,gemini}.
 * The Gemini variant needs {@code GEMINI_API_KEY}; its product vectors are
 * cached under {@code target/search-eval/cache} so a second run does not spend
 * five thousand embedding calls again.
 */
@Tag("eval")
@SpringBootTest
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SearchEvaluationTest extends PostgresTestBase {

	private static final Path OUT = Path.of("target", "search-eval");
	private static final String GEMINI_KEY = System.getenv("GEMINI_API_KEY");

	@DynamicPropertySource
	static void geminiKey(DynamicPropertyRegistry registry) {
		if (GEMINI_KEY != null && !GEMINI_KEY.isBlank()) {
			registry.add("gemini.api.key", () -> GEMINI_KEY);
		}
	}

	/** Field injection: a spy has no constructor equivalent (see junit-platform.properties). */
	@SpyBean
	EmbeddingService embeddingService;

	private final CatalogueSearchService search;
	private final CatalogueImportService importer;
	private final EmbeddingJobService embeddingJob;
	private final JdbcTemplate jdbc;

	SearchEvaluationTest(CatalogueSearchService search, CatalogueImportService importer,
			EmbeddingJobService embeddingJob, JdbcTemplate jdbc) {
		this.search = search;
		this.importer = importer;
		this.embeddingJob = embeddingJob;
		this.jdbc = jdbc;
	}

	@Test
	@Order(1)
	void quality() throws Exception {
		loadCatalogue("catalogue-5k.csv.gz");
		List<JudgedQuery> queries = JudgedQuery.load();
		SearchEvaluator evaluator = new SearchEvaluator(queries);
		Map<Integer, String> externalIds = externalIds();

		List<SearchEvaluator.VariantResult> results = new ArrayList<>();
		for (String variant : variants()) {
			if (!prepare(variant, "5k")) {
				continue;
			}
			results.add(evaluator.run(variant, q -> run(q, externalIds)));
		}
		Map<String, Object> extra = new LinkedHashMap<>();
		extra.put("catalogue", productCount() + " products (catalogue-5k.csv.gz)");
		extra.put("run at", Instant.now().toString());
		SearchEvaluator.write(OUT, "Search quality", results, extra);
	}

	/**
	 * 1,000 searches against 50,000 products after 100 warm-up searches, cycling
	 * through the judged queries. Server-side time: the service call, without
	 * HTTP, which is what the latency budget is defined on.
	 */
	@Test
	@Order(2)
	void latency() throws Exception {
		if (!Boolean.parseBoolean(System.getProperty("search.eval.latency", "true"))) {
			return;
		}
		loadCatalogue("catalogue-50k.csv.gz");
		List<JudgedQuery> queries = JudgedQuery.load();
		Map<Integer, String> externalIds = externalIds();

		StringBuilder md = new StringBuilder("# Search latency\n\n");
		md.append("- catalogue: ").append(productCount()).append(" products (catalogue-50k.csv.gz)\n");
		md.append("- 100 warm-up searches, then 1,000 measured, cycling the 50 judged queries\n\n");
		md.append("| variant | p50 ms | p95 ms | p99 ms | max ms |\n|---|---|---|---|---|\n");
		Map<String, Object> json = new LinkedHashMap<>();
		for (String variant : variants()) {
			if (!prepare(variant, "50k")) {
				continue;
			}
			for (int i = 0; i < 100; i++) {
				run(queries.get(i % queries.size()).query(), externalIds);
			}
			List<Double> samples = new ArrayList<>();
			for (int i = 0; i < 1000; i++) {
				long start = System.nanoTime();
				run(queries.get(i % queries.size()).query(), externalIds);
				samples.add((System.nanoTime() - start) / 1_000_000.0);
			}
			double p50 = SearchMetrics.percentile(samples, 50);
			double p95 = SearchMetrics.percentile(samples, 95);
			double p99 = SearchMetrics.percentile(samples, 99);
			double max = SearchMetrics.percentile(samples, 100);
			md.append(String.format(Locale.ROOT, "| %s | %.1f | %.1f | %.1f | %.1f |%n", variant, p50, p95, p99, max));
			json.put(variant, Map.of("p50", p50, "p95", p95, "p99", p99, "max", max));
		}
		Files.createDirectories(OUT);
		Files.writeString(OUT.resolve("latency.md"), md);
		new com.fasterxml.jackson.databind.ObjectMapper().writeValue(OUT.resolve("latency.json").toFile(), json);
	}

	// ------------------------------------------------------------------ variants

	private static List<String> variants() {
		return List.of(System.getProperty("search.eval.variants", "keyword").split(","));
	}

	/**
	 * Puts the database and the search service into the state a variant needs.
	 *
	 * @return false when the variant cannot run here (no key), so it is skipped
	 *         and says so in the log rather than reporting numbers it did not measure
	 */
	private boolean prepare(String variant, String catalogue) throws Exception {
		Mockito.reset(embeddingService);
		switch (variant) {
			case "keyword" -> {
				// The service's own fallback path: no query vector, keyword ranking only.
				doThrow(new IllegalStateException("evaluation: keyword only")).when(embeddingService)
						.embedQuery(anyString());
				return true;
			}
			case "gemini" -> {
				if (GEMINI_KEY == null || GEMINI_KEY.isBlank()) {
					System.out.println("[search-eval] GEMINI_API_KEY not set; skipping the gemini variant");
					return false;
				}
				if ("50k".equals(catalogue)) {
					// Fifty thousand Gemini embeddings is hours on a rate-limited
					// key; the Gemini latency is reported from the 5k quality run.
					System.out.println("[search-eval] gemini is not run at 50k; see the quality report's latency");
					return false;
				}
				return embedWithCache("gemini-" + catalogue);
			}
			default -> throw new IllegalArgumentException("Unknown variant " + variant);
		}
	}

	/**
	 * Loads cached vectors if they cover the catalogue; otherwise embeds and
	 * caches them.
	 *
	 * @return false when the catalogue could not be fully embedded (a quota ran
	 *         out): a variant measured on part of the catalogue would not be
	 *         comparable, so it is skipped
	 */
	private boolean embedWithCache(String cacheName) throws Exception {
		Path cache = OUT.resolve("cache").resolve(cacheName + ".tsv");
		if (Files.exists(cache)) {
			List<Object[]> rows = new ArrayList<>();
			for (String line : Files.readAllLines(cache)) {
				int tab = line.indexOf('\t');
				rows.add(new Object[] { line.substring(tab + 1), line.substring(0, tab) });
			}
			jdbc.batchUpdate("UPDATE product SET embedding = CAST(? AS vector) WHERE external_id = ?", rows);
		}
		if (missingEmbeddings() > 0) {
			Instant start = Instant.now();
			embeddingJob.start(false);
			while (embeddingJob.status().state() == EmbeddingJobService.State.RUNNING) {
				// A quota that has run out for the day shows as one backoff
				// after another; stop rather than wait hours for the job to give up.
				if (embeddingJob.status().backoffSeconds() >= 120) {
					embeddingJob.stop();
				}
				Thread.sleep(2000);
			}
			System.out.printf("[search-eval] embedding job %s in %s, %d still missing%n",
					embeddingJob.status().state(), Duration.between(start, Instant.now()), missingEmbeddings());
			Files.createDirectories(cache.getParent());
			List<String> lines = jdbc.query(
					"SELECT external_id, embedding::text FROM product WHERE embedding IS NOT NULL",
					(rs, n) -> rs.getString(1) + "\t" + rs.getString(2));
			Files.write(cache, lines);
		}
		if (missingEmbeddings() > 0) {
			System.out.printf("[search-eval] %d products have no vector (%s); skipping this variant%n",
					missingEmbeddings(), embeddingJob.status().lastError());
			return false;
		}
		return true;
	}

	// ----------------------------------------------------------------- helpers

	private SearchEvaluator.Hits run(String text, Map<Integer, String> externalIds) {
		CatalogueQuery query = new CatalogueQuery();
		query.setQ(text);
		query.setSize(SearchMetrics.K);
		CatalogueSearchService.Page page = search.search(query);
		List<String> ranked = page.items().stream().map(ProductResponse::getId).map(externalIds::get).toList();
		return new SearchEvaluator.Hits(ranked, page.totalItems());
	}

	/**
	 * Replaces the catalogue with an evaluation file. The seed grocery products
	 * are removed too: the judgments cover only the generated catalogue, and a
	 * product nobody judged would count as irrelevant wherever it ranked.
	 */
	private void loadCatalogue(String resource) throws IOException {
		jdbc.update("DELETE FROM product");
		try (InputStream in = getClass().getResourceAsStream("/search-eval/" + resource)) {
			importer.importCsv(in);
		}
	}

	private Map<Integer, String> externalIds() {
		Map<Integer, String> ids = new HashMap<>();
		jdbc.query("SELECT product_id, external_id FROM product", rs -> {
			ids.put(rs.getInt(1), rs.getString(2));
		});
		return ids;
	}

	private long productCount() {
		Long n = jdbc.queryForObject("SELECT count(*) FROM product", Long.class);
		return n == null ? 0 : n;
	}

	private long missingEmbeddings() {
		Long n = jdbc.queryForObject("SELECT count(*) FROM product WHERE embedding IS NULL", Long.class);
		return n == null ? 0 : n;
	}
}

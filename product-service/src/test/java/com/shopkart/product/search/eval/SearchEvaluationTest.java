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

import com.shopkart.product.ai.CatalogueSearchService;
import com.shopkart.product.ai.EmbeddingJobService;
import com.shopkart.product.ai.EmbeddingService;
import com.shopkart.product.catalogue.CatalogueImportService;
import com.shopkart.product.catalogue.SuggestionService;
import com.shopkart.product.dto.CatalogueQuery;
import com.shopkart.product.dto.ProductResponse;
import com.shopkart.product.search.SearchProperties;
import com.shopkart.product.search.embedding.CachingSearchEmbedder;
import com.shopkart.product.search.embedding.SearchEmbedder;
import com.shopkart.product.search.embedding.SearchEmbedderConfig;
import com.shopkart.support.PostgresTestBase;

/**
 * The search evaluation: quality on the 5,000-product judged catalogue, then
 * latency on all 50,000.
 *
 * <p>Tagged {@code eval} and excluded from the normal build; run it with
 * {@code ./mvnw -pl common,product-service verify -Peval}. Reports land in
 * {@code product-service/target/search-eval/}.
 *
 * <p>System properties:
 * <ul>
 * <li>{@code search.eval.variants} - comma-separated: {@code keyword} (no
 * vectors), {@code bge}, {@code bge+instruction}, {@code e5}</li>
 * <li>{@code search.eval.margins} - vector margins to sweep on the tuning
 * queries for every vector variant, e.g. {@code 0.02,0.05,0.1}</li>
 * <li>{@code search.eval.latency} - false skips the 50,000-product benchmark</li>
 * <li>{@code search.eval.e5-dir} - where the e5 ONNX export lives</li>
 * <li>{@code search.eval.sweep} - any SearchProperties setting to sweep on the
 * tuning queries for every vector variant, e.g.
 * {@code categoryBoost:0,0.005,0.01}</li>
 * </ul>
 *
 * <p>A variant name ending in {@code -raw} runs with query understanding off
 * ({@code e5-raw}), so its effect can be measured in the same run.
 */
@Tag("eval")
@SpringBootTest
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SearchEvaluationTest extends PostgresTestBase {

	private static final Path OUT = Path.of("target", "search-eval");

	/**
	 * Each model's absolute vector cutoff, as tuned in Phase 3 on the tuning
	 * queries (sweep.md) and documented beside app.search.max-vector-distance.
	 * Distances are not comparable across models, so every variant is measured
	 * at its own.
	 */
	private static final Map<String, Double> TUNED_MAX_DISTANCE = Map.of(
			"bge", 0.35, "bge+instruction", 0.35, "e5", 0.16);

	/** Field injection: a spy has no constructor equivalent (see junit-platform.properties). */
	@SpyBean
	EmbeddingService embeddingService;

	private final CatalogueSearchService search;
	private final CatalogueImportService importer;
	private final EmbeddingJobService embeddingJob;
	private final CachingSearchEmbedder embedder;
	private final SearchProperties settings;
	private final JdbcTemplate jdbc;
	private final SuggestionService suggestions;

	/** The model whose product vectors are in the database now, so a variant reuses them when it can. */
	private String documentsEmbeddedWith;
	private final Map<String, SearchEmbedder> models = new HashMap<>();
	private final Map<String, Object> notes = new LinkedHashMap<>();

	SearchEvaluationTest(CatalogueSearchService search, CatalogueImportService importer,
			EmbeddingJobService embeddingJob, CachingSearchEmbedder embedder, SearchProperties settings,
			JdbcTemplate jdbc, SuggestionService suggestions) {
		this.search = search;
		this.importer = importer;
		this.embeddingJob = embeddingJob;
		this.embedder = embedder;
		this.settings = settings;
		this.jdbc = jdbc;
		this.suggestions = suggestions;
	}

	@Test
	@Order(1)
	void quality() throws Exception {
		loadCatalogue("catalogue-5k.csv.gz");
		List<JudgedQuery> queries = JudgedQuery.load();
		Map<Integer, String> externalIds = externalIds();

		List<SearchEvaluator.VariantResult> results = new ArrayList<>();
		StringBuilder sweep = new StringBuilder("# Vector margin sweep (tuning queries only)\n\n");
		for (String variant : variants()) {
			if (!prepare(variant, "5k")) {
				continue;
			}
			if (!isKeyword(variant)) {
				sweepMargins(variant, queries, externalIds, sweep);
				sweepSetting(variant, queries, externalIds, sweep);
			}
			results.add(new SearchEvaluator(queries).run(variant, q -> run(q, externalIds)));
		}
		notes.put("catalogue", productCount() + " products (catalogue-5k.csv.gz)");
		notes.put("vector margin", settings.getVectorMargin());
		notes.put("max vector distance", TUNED_MAX_DISTANCE);
		notes.put("run at", Instant.now().toString());
		SearchEvaluator.write(OUT, "Search quality", results, notes);
		Files.writeString(OUT.resolve("sweep.md"), sweep);
	}

	/**
	 * The margin is tuned on the tuning queries alone; the holdout queries never
	 * influence a setting. Each margin's tuning NDCG@10 goes into sweep.md, and
	 * the configured margin is restored afterwards.
	 */
	private void sweepMargins(String variant, List<JudgedQuery> queries, Map<Integer, String> externalIds,
			StringBuilder out) throws Exception {
		String spec = System.getProperty("search.eval.margins", "");
		if (spec.isBlank()) {
			return;
		}
		List<JudgedQuery> tuning = queries.stream().filter(q -> q.split().equals("tuning")).toList();
		double configured = settings.getVectorMargin();
		double configuredCeiling = settings.getMaxVectorDistance();
		String[] ceilings = System.getProperty("search.eval.ceilings", String.valueOf(configuredCeiling)).split(",");
		out.append("## ").append(variant)
				.append("\n\n| ceiling | margin | tuning NDCG@10 | tuning recall@10 | zero-result | nothing found |\n")
				.append("|---|---|---|---|---|---|\n");
		for (String c : ceilings) {
			settings.setMaxVectorDistance(Double.parseDouble(c));
			for (String m : spec.split(",")) {
				settings.setVectorMargin(Double.parseDouble(m));
				var summary = new SearchEvaluator(tuning).run(variant, q -> run(q, externalIds)).groups().get("all");
				out.append(String.format(Locale.ROOT, "| %s | %s | %.3f | %.3f | %.3f | %s |%n", c, m,
						summary.ndcgAt10(), summary.recallAt10(), summary.zeroResultRate(),
						summary.nullQueriesEmpty() == null ? "-"
								: String.format(Locale.ROOT, "%.2f", summary.nullQueriesEmpty())));
			}
		}
		out.append('\n');
		settings.setVectorMargin(configured);
		settings.setMaxVectorDistance(configuredCeiling);
	}

	/**
	 * 1,000 searches against 50,000 products after 100 warm-up searches, cycling
	 * through the judged queries. Server-side time: the service call, without
	 * HTTP, which is what the latency budget is defined on.
	 *
	 * <p>Measured twice for vector variants. The 50 queries repeat, so with the
	 * query-vector cache every search after the first round skips the model;
	 * "uncached" empties the cache before every search, so each one pays for
	 * embedding its query - the cost of a query nobody has typed today. The
	 * budget is judged on the uncached figure.
	 */
	@Test
	@Order(2)
	void latency() throws Exception {
		if (!Boolean.parseBoolean(System.getProperty("search.eval.latency", "true"))) {
			return;
		}
		loadCatalogue("catalogue-50k.csv.gz");
		documentsEmbeddedWith = null;
		List<JudgedQuery> queries = JudgedQuery.load();
		Map<Integer, String> externalIds = externalIds();

		StringBuilder md = new StringBuilder("# Search latency\n\n");
		md.append("- catalogue: ").append(productCount()).append(" products (catalogue-50k.csv.gz)\n");
		md.append("- 100 warm-up searches, then 1,000 measured, cycling the 50 judged queries\n\n");
		md.append("| variant | query cache | p50 ms | p95 ms | p99 ms | max ms |\n|---|---|---|---|---|---|\n");
		Map<String, Object> json = new LinkedHashMap<>();

		// Suggestions, as typed: every prefix of every judged query from two
		// letters on, the way the search box asks for them while typing. Warmed
		// up with two full passes, alternating with and without a department:
		// the first thousand calls after a refresh run on a cold cache and
		// measured several times slower (SEARCH_RESULTS.md, Phase 7). Then
		// 1,000 measured. Target: p95 under 30 ms.
		suggestions.refresh();
		List<String> prefixes = new ArrayList<>();
		for (JudgedQuery q : queries) {
			for (int n = 2; n <= q.query().length(); n++) {
				prefixes.add(q.query().substring(0, n));
			}
		}
		for (int i = 0; i < prefixes.size() * 2; i++) {
			suggestions.suggest(prefixes.get(i % prefixes.size()), 8, i % 2 == 0 ? null : 33);
		}
		List<Double> suggestSamples = new ArrayList<>();
		for (int i = 0; i < 1000; i++) {
			long start = System.nanoTime();
			suggestions.suggest(prefixes.get(i % prefixes.size()), 8);
			suggestSamples.add((System.nanoTime() - start) / 1_000_000.0);
		}
		md.append(String.format(Locale.ROOT, "| suggest | - | %.1f | %.1f | %.1f | %.1f |%n",
				SearchMetrics.percentile(suggestSamples, 50), SearchMetrics.percentile(suggestSamples, 95),
				SearchMetrics.percentile(suggestSamples, 99), SearchMetrics.percentile(suggestSamples, 100)));
		json.put("suggest", Map.of("p50", SearchMetrics.percentile(suggestSamples, 50), "p95",
				SearchMetrics.percentile(suggestSamples, 95)));
		// The same while browsing a department (Fashion, which has three
		// sub-departments), which adds the department-word ranking.
		List<Double> contextSamples = new ArrayList<>();
		for (int i = 0; i < 1000; i++) {
			long start = System.nanoTime();
			suggestions.suggest(prefixes.get(i % prefixes.size()), 8, 33);
			contextSamples.add((System.nanoTime() - start) / 1_000_000.0);
		}
		md.append(String.format(Locale.ROOT, "| suggest, in a department | - | %.1f | %.1f | %.1f | %.1f |%n",
				SearchMetrics.percentile(contextSamples, 50), SearchMetrics.percentile(contextSamples, 95),
				SearchMetrics.percentile(contextSamples, 99), SearchMetrics.percentile(contextSamples, 100)));
		for (String variant : variants()) {
			if (!prepare(variant, "50k")) {
				continue;
			}
			for (boolean cached : isKeyword(variant) ? List.of(true) : List.of(true, false)) {
				for (int i = 0; i < 100; i++) {
					run(queries.get(i % queries.size()).query(), externalIds);
				}
				List<Double> samples = new ArrayList<>();
				for (int i = 0; i < 1000; i++) {
					if (!cached) {
						embedder.use(embedder.current());
					}
					long start = System.nanoTime();
					run(queries.get(i % queries.size()).query(), externalIds);
					samples.add((System.nanoTime() - start) / 1_000_000.0);
				}
				double p50 = SearchMetrics.percentile(samples, 50);
				double p95 = SearchMetrics.percentile(samples, 95);
				double p99 = SearchMetrics.percentile(samples, 99);
				double max = SearchMetrics.percentile(samples, 100);
				String mode = isKeyword(variant) ? "-" : cached ? "warm" : "uncached";
				md.append(String.format(Locale.ROOT, "| %s | %s | %.1f | %.1f | %.1f | %.1f |%n", variant, mode, p50,
						p95, p99, max));
				json.put(variant + "/" + mode, Map.of("p50", p50, "p95", p95, "p99", p99, "max", max));
			}
		}
		md.append("\n");
		notes.forEach((k, v) -> md.append("- ").append(k).append(": ").append(v).append('\n'));
		Runtime rt = Runtime.getRuntime();
		md.append(String.format(Locale.ROOT, "- JVM heap in use after the benchmark: %d MB (max %d MB)%n",
				(rt.totalMemory() - rt.freeMemory()) / (1024 * 1024), rt.maxMemory() / (1024 * 1024)));
		Files.createDirectories(OUT);
		Files.writeString(OUT.resolve("latency.md"), md);
		new com.fasterxml.jackson.databind.ObjectMapper().writeValue(OUT.resolve("latency.json").toFile(), json);
	}

	// ------------------------------------------------------------------ variants

	private static List<String> variants() {
		return List.of(System.getProperty("search.eval.variants", "keyword,bge").split(","));
	}

	/**
	 * Puts the database and the search service into the state a variant needs:
	 * the right query model, and product vectors from the right document model,
	 * re-embedding only when the document model changed ("bge" and
	 * "bge+instruction" share product vectors; only the query side differs).
	 *
	 * @return false when the variant cannot run here, so it is skipped and says
	 *         so in the log rather than reporting numbers it did not measure
	 */
	private boolean prepare(String variant, String catalogue) throws Exception {
		Mockito.reset(embeddingService);
		settings.setUnderstanding(!variant.endsWith("-raw"));
		variant = base(variant);
		settings.setMaxVectorDistance(TUNED_MAX_DISTANCE.getOrDefault(variant, settings.getMaxVectorDistance()));
		if (variant.equals("keyword")) {
			// The service's own fallback path: no query vector, keyword ranking only.
			doThrow(new IllegalStateException("evaluation: keyword only")).when(embeddingService)
					.embedQuery(anyString());
			return true;
		}
		SearchEmbedder model = model(variant);
		if (model == null) {
			return false;
		}
		embedder.use(model);
		String documentModel = variant.equals("bge+instruction") ? "bge" : variant;
		if (!documentModel.equals(documentsEmbeddedWith)) {
			jdbc.update("UPDATE product SET embedding = NULL");
			Instant start = Instant.now();
			embeddingJob.start(false);
			while (embeddingJob.status().state() == EmbeddingJobService.State.RUNNING) {
				Thread.sleep(250);
			}
			Duration took = Duration.between(start, Instant.now());
			EmbeddingJobService.Status status = embeddingJob.status();
			notes.put("embedding " + catalogue + " with " + model.name(), String.format(Locale.ROOT,
					"%d products in %.1f s (%.0f/s), %d skipped", status.embedded(), took.toMillis() / 1000.0,
					status.embedded() / Math.max(0.001, took.toMillis() / 1000.0), status.skipped()));
			if (status.remaining() > 0) {
				System.out.printf("[search-eval] %d products have no vector (%s); skipping %s%n", status.remaining(),
						status.lastError(), variant);
				return false;
			}
			documentsEmbeddedWith = documentModel;
			settle();
		}
		return true;
	}

	private SearchEmbedder model(String variant) {
		return models.computeIfAbsent(variant, v -> {
			long start = System.currentTimeMillis();
			SearchEmbedder m = switch (v) {
				case "bge" -> SearchEmbedderConfig.bge(false);
				case "bge+instruction" -> SearchEmbedderConfig.bge(true);
				case "e5" -> {
					Path dir = Path.of(System.getProperty("search.eval.e5-dir",
							System.getProperty("user.home") + "/.cache/shopkart-models/multilingual-e5-small"));
					if (!Files.exists(dir.resolve("model_quantized.onnx"))) {
						System.out.println("[search-eval] no e5 model in " + dir + "; skipping e5");
						yield null;
					}
					yield SearchEmbedderConfig.e5(dir);
				}
				default -> throw new IllegalArgumentException("Unknown variant " + v);
			};
			if (m != null) {
				m.embedQuery("warm up");
				notes.put("load " + m.name(), (System.currentTimeMillis() - start) + " ms");
			}
			return m;
		});
	}

	/** The model part of a variant name: "e5-raw" is e5 with understanding off. */
	private static String base(String variant) {
		return variant.endsWith("-raw") ? variant.substring(0, variant.length() - "-raw".length()) : variant;
	}

	private static boolean isKeyword(String variant) {
		return base(variant).equals("keyword");
	}

	/**
	 * Sweeps SearchProperties settings on the tuning queries, one at a time with
	 * the others at their configured values, as
	 * {@code search.eval.sweep=name:v1,v2;other:v1,v2}. Each value it had is
	 * restored.
	 */
	private void sweepSetting(String variant, List<JudgedQuery> queries, Map<Integer, String> externalIds,
			StringBuilder out) throws Exception {
		String specs = System.getProperty("search.eval.sweep", "");
		for (String spec : specs.split(";")) {
			if (!spec.isBlank()) {
				sweepOne(variant, spec.strip(), queries, externalIds, out);
			}
		}
	}

	private void sweepOne(String variant, String spec, List<JudgedQuery> queries, Map<Integer, String> externalIds,
			StringBuilder out) throws Exception {
		String name = spec.substring(0, spec.indexOf(':'));
		var bean = new org.springframework.beans.BeanWrapperImpl(settings);
		Object original = bean.getPropertyValue(name);
		List<JudgedQuery> tuning = queries.stream().filter(q -> q.split().equals("tuning")).toList();
		out.append("## ").append(variant).append(": ").append(name)
				.append("\n\n| value | tuning NDCG@10 | tuning recall@10 | tuning MRR@10 | zero-result |\n")
				.append("|---|---|---|---|---|\n");
		for (String value : spec.substring(spec.indexOf(':') + 1).split(",")) {
			bean.setPropertyValue(name, value);
			var summary = new SearchEvaluator(tuning).run(variant, q -> run(q, externalIds)).groups().get("all");
			out.append(String.format(Locale.ROOT, "| %s | %.3f | %.3f | %.3f | %.3f |%n", value, summary.ndcgAt10(),
					summary.recallAt10(), summary.mrrAt10(), summary.zeroResultRate()));
		}
		out.append('\n');
		bean.setPropertyValue(name, original);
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
		settle();
	}

	/**
	 * Vacuums and analyses the table after a bulk write. Rewriting every row
	 * leaves a dead copy of each behind and the planner's statistics describing
	 * the table as it was; autovacuum fixes both a while later, and measuring
	 * before it has would time the cleanup instead of the search.
	 */
	private void settle() {
		jdbc.execute("VACUUM ANALYZE product");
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
}

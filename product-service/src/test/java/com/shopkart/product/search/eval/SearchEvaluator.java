package com.shopkart.product.search.eval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Runs every judged query through one search variant and scores it.
 *
 * <p>Deliberately ignorant of how search works: a variant is a function from
 * query text to ranked external ids, so the same harness measures the keyword
 * baseline, Gemini, and whatever replaces them, and a number in one row of
 * SEARCH_RESULTS.md is comparable with every other.
 */
final class SearchEvaluator {

	/** What a variant returns for one query. */
	record Hits(List<String> rankedExternalIds, long totalItems) {
	}

	@FunctionalInterface
	interface SearchFunction {
		Hits search(String query) throws Exception;
	}

	record QueryResult(JudgedQuery query, List<String> top, long totalItems, double recall, double ndcg, double mrr,
			double latencyMs) {
	}

	/** Averages over one group of queries (all, tuning, holdout, or one type). */
	record Summary(int queries, double recallAt10, double ndcgAt10, double mrrAt10, double zeroResultRate,
			Double nullQueriesEmpty, double latencyP50Ms, double latencyP95Ms) {
	}

	record VariantResult(String name, Map<String, Summary> groups, List<QueryResult> perQuery) {
	}

	private final List<JudgedQuery> queries;

	SearchEvaluator(List<JudgedQuery> queries) {
		this.queries = queries;
	}

	/**
	 * Every query once to warm caches and JIT, then every query measured once.
	 * Latency here is the quality run's per-query time on the evaluation
	 * catalogue; the latency budget is judged by the separate 50,000-product
	 * benchmark.
	 */
	VariantResult run(String name, SearchFunction variant) throws Exception {
		for (JudgedQuery q : queries) {
			variant.search(q.query());
		}
		List<QueryResult> results = new ArrayList<>();
		for (JudgedQuery q : queries) {
			long start = System.nanoTime();
			Hits hits = variant.search(q.query());
			double ms = (System.nanoTime() - start) / 1_000_000.0;
			List<String> ranked = hits.rankedExternalIds();
			results.add(new QueryResult(q, ranked.stream().limit(SearchMetrics.K).toList(), hits.totalItems(),
					SearchMetrics.recallAt10(q, ranked), SearchMetrics.ndcgAt10(q, ranked),
					SearchMetrics.mrrAt10(q, ranked), ms));
		}

		Map<String, Summary> groups = new LinkedHashMap<>();
		groups.put("all", summarise(results, r -> true));
		groups.put("tuning", summarise(results, r -> r.query().split().equals("tuning")));
		groups.put("holdout", summarise(results, r -> r.query().split().equals("holdout")));
		for (String type : queries.stream().map(JudgedQuery::type).distinct().toList()) {
			groups.put("type:" + type, summarise(results, r -> r.query().type().equals(type)));
		}
		return new VariantResult(name, groups, results);
	}

	private static Summary summarise(List<QueryResult> all, Predicate<QueryResult> filter) {
		List<QueryResult> group = all.stream().filter(filter).toList();
		List<QueryResult> scored = group.stream().filter(r -> !r.query().expectsNothing()).toList();
		List<QueryResult> nothingExpected = group.stream().filter(r -> r.query().expectsNothing()).toList();
		double recall = scored.stream().mapToDouble(QueryResult::recall).average().orElse(Double.NaN);
		double ndcg = scored.stream().mapToDouble(QueryResult::ndcg).average().orElse(Double.NaN);
		double mrr = scored.stream().mapToDouble(QueryResult::mrr).average().orElse(Double.NaN);
		double zero = scored.isEmpty() ? Double.NaN
				: (double) scored.stream().filter(r -> r.totalItems() == 0).count() / scored.size();
		Double empty = nothingExpected.isEmpty() ? null
				: (double) nothingExpected.stream().filter(r -> r.totalItems() == 0).count() / nothingExpected.size();
		List<Double> latencies = group.stream().map(QueryResult::latencyMs).toList();
		return new Summary(group.size(), recall, ndcg, mrr, zero, empty,
				SearchMetrics.percentile(latencies, 50), SearchMetrics.percentile(latencies, 95));
	}

	// ------------------------------------------------------------------ report

	static void write(Path dir, String title, List<VariantResult> variants, Map<String, Object> extra)
			throws IOException {
		Files.createDirectories(dir);
		StringBuilder md = new StringBuilder("# ").append(title).append("\n\n");
		md.append("Queries: ").append(JudgedQuery.RESOURCE).append(" (draft judgments).\n");
		md.append("recall@10 is capped at min(10, relevant); MRR counts grade >= 2; ")
				.append("\"empty\" is the share of should-find-nothing queries that returned nothing.\n\n");
		extra.forEach((k, v) -> md.append("- ").append(k).append(": ").append(v).append('\n'));

		for (VariantResult v : variants) {
			md.append("\n## ").append(v.name()).append("\n\n");
			md.append("| group | n | recall@10 | NDCG@10 | MRR@10 | zero-result | empty | p50 ms | p95 ms |\n");
			md.append("|---|---|---|---|---|---|---|---|---|\n");
			v.groups().forEach((group, s) -> md.append(String.format(Locale.ROOT,
					"| %s | %d | %s | %s | %s | %s | %s | %.1f | %.1f |%n", group, s.queries(), fmt(s.recallAt10()),
					fmt(s.ndcgAt10()), fmt(s.mrrAt10()), fmt(s.zeroResultRate()),
					s.nullQueriesEmpty() == null ? "-" : fmt(s.nullQueriesEmpty()), s.latencyP50Ms(),
					s.latencyP95Ms())));
			md.append("\n<details><summary>Per query</summary>\n\n");
			md.append("| query | type | split | NDCG@10 | recall@10 | total | ms |\n|---|---|---|---|---|---|---|\n");
			for (QueryResult r : v.perQuery()) {
				md.append(String.format(Locale.ROOT, "| %s | %s | %s | %.3f | %.3f | %d | %.1f |%n",
						r.query().query(), r.query().type(), r.query().split(), r.ndcg(), r.recall(), r.totalItems(),
						r.latencyMs()));
			}
			md.append("\n</details>\n");
		}
		Files.writeString(dir.resolve("report.md"), md);

		Map<String, Object> json = new LinkedHashMap<>();
		json.put("title", title);
		json.putAll(extra);
		List<Map<String, Object>> variantJson = new ArrayList<>();
		for (VariantResult v : variants) {
			Map<String, Object> vj = new LinkedHashMap<>();
			vj.put("name", v.name());
			vj.put("groups", v.groups());
			vj.put("perQuery", v.perQuery().stream().map(r -> Map.of("id", r.query().id(), "query",
					r.query().query(), "top", r.top(), "total", r.totalItems(), "ndcg", r.ndcg(), "recall",
					r.recall(), "mrr", r.mrr(), "ms", r.latencyMs())).toList());
			variantJson.add(vj);
		}
		json.put("variants", variantJson);
		new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(dir.resolve("report.json").toFile(),
				json);
	}

	static String fmt(double value) {
		return Double.isNaN(value) ? "-" : String.format(Locale.ROOT, "%.3f", value);
	}
}

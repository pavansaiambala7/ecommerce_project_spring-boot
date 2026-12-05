package com.shopkart.product.search.eval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The ranking metrics, computed per query and averaged per group.
 *
 * <p>Definitions, so the numbers in SEARCH_RESULTS.md mean one thing:
 *
 * <ul>
 * <li><b>recall@10</b> - relevant products (grade 1 or more) in the top ten,
 * divided by the number that <i>could</i> fit in ten: min(10, relevant). Plain
 * recall would divide by all 218 laptops for "laptops" and report 0.05 for a
 * perfect first page, which says nothing about the search.</li>
 * <li><b>NDCG@10</b> - graded gain 2^grade - 1, discounted by log2(rank + 1),
 * divided by the same sum for the best possible ordering of the judged
 * products.</li>
 * <li><b>MRR@10</b> - 1 / rank of the first "good" result (grade 2 or more);
 * 0 when none is in the top ten. "Acceptable" does not count: for a query like
 * "gift for mom" almost anything in Women's Fashion is acceptable, and MRR would
 * stop telling the engines apart.</li>
 * </ul>
 *
 * <p>"Should find nothing" queries have no relevant products, so they are left
 * out of these three averages and judged only on whether they returned nothing.
 */
final class SearchMetrics {

	static final int K = 10;

	private SearchMetrics() {
	}

	static double recallAt10(JudgedQuery q, List<String> ranked) {
		long relevant = q.judgments().values().stream().filter(g -> g >= 1).count();
		if (relevant == 0) {
			return 0;
		}
		long found = ranked.stream().limit(K).filter(id -> q.grade(id) >= 1).count();
		return (double) found / Math.min(K, relevant);
	}

	static double ndcgAt10(JudgedQuery q, List<String> ranked) {
		double dcg = 0;
		for (int i = 0; i < Math.min(K, ranked.size()); i++) {
			dcg += gain(q.grade(ranked.get(i))) / log2(i + 2);
		}
		List<Integer> ideal = new ArrayList<>(q.judgments().values());
		ideal.sort(Comparator.reverseOrder());
		double idcg = 0;
		for (int i = 0; i < Math.min(K, ideal.size()); i++) {
			idcg += gain(ideal.get(i)) / log2(i + 2);
		}
		return idcg == 0 ? 0 : dcg / idcg;
	}

	static double mrrAt10(JudgedQuery q, List<String> ranked) {
		for (int i = 0; i < Math.min(K, ranked.size()); i++) {
			if (q.grade(ranked.get(i)) >= 2) {
				return 1.0 / (i + 1);
			}
		}
		return 0;
	}

	/** Nearest-rank percentile: the smallest value with at least p% of samples at or below it. */
	static double percentile(List<Double> samples, double p) {
		if (samples.isEmpty()) {
			return 0;
		}
		List<Double> sorted = new ArrayList<>(samples);
		sorted.sort(null);
		int rank = (int) Math.ceil(p / 100.0 * sorted.size());
		return sorted.get(Math.max(0, Math.min(sorted.size() - 1, rank - 1)));
	}

	private static double gain(int grade) {
		return Math.pow(2, grade) - 1;
	}

	private static double log2(double x) {
		return Math.log(x) / Math.log(2);
	}
}

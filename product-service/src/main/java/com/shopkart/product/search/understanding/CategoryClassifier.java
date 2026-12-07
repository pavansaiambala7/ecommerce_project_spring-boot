package com.shopkart.product.search.understanding;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Predicts which departments a query is about, with a multinomial Naive Bayes
 * model trained on the catalogue's own product titles.
 *
 * <p>Why this model: the training data is free and already labelled - every
 * product title is filed under a category - so it needs no user behaviour and
 * works on day one. Naive Bayes trains in one pass over fifty thousand titles,
 * in well under a second, so it can retrain after every import; and it is
 * honest about uncertainty, which matters because the prediction is used as a
 * ranking boost, and only as a hard filter when it is nearly certain.
 *
 * <p>Laplace smoothing (add one) keeps a word the model never saw with a
 * category from zeroing that category out; a query word unseen in every
 * category is skipped, since it says nothing about any of them.
 */
public final class CategoryClassifier {

	public record Prediction(int categoryId, double probability) {
	}

	private final Map<Integer, Double> logPriors = new HashMap<>();
	private final Map<Integer, Map<String, Integer>> wordCounts = new HashMap<>();
	private final Map<Integer, Integer> totalWords = new HashMap<>();
	private final java.util.Set<String> vocabulary = new java.util.HashSet<>();

	/** @param titles one entry per product: (category id, title) */
	public static CategoryClassifier train(List<Map.Entry<Integer, String>> titles) {
		CategoryClassifier model = new CategoryClassifier();
		Map<Integer, Integer> documents = new HashMap<>();
		for (Map.Entry<Integer, String> t : titles) {
			documents.merge(t.getKey(), 1, Integer::sum);
			Map<String, Integer> counts = model.wordCounts.computeIfAbsent(t.getKey(), k -> new HashMap<>());
			for (String word : tokens(t.getValue())) {
				counts.merge(word, 1, Integer::sum);
				model.totalWords.merge(t.getKey(), 1, Integer::sum);
				model.vocabulary.add(word);
			}
		}
		double n = titles.size();
		documents.forEach((category, count) -> model.logPriors.put(category, Math.log(count / n)));
		return model;
	}

	/**
	 * The {@code k} most likely categories with probabilities that sum to one
	 * across all categories. Empty when no word of the query is known.
	 */
	public List<Prediction> predict(String text, int k) {
		List<String> words = tokens(text).stream().filter(vocabulary::contains).toList();
		if (words.isEmpty() || logPriors.isEmpty()) {
			return List.of();
		}
		int v = vocabulary.size();
		Map<Integer, Double> scores = new HashMap<>();
		for (Map.Entry<Integer, Double> prior : logPriors.entrySet()) {
			int category = prior.getKey();
			Map<String, Integer> counts = wordCounts.get(category);
			double denominator = totalWords.getOrDefault(category, 0) + v;
			double score = prior.getValue();
			for (String w : words) {
				score += Math.log((counts.getOrDefault(w, 0) + 1) / denominator);
			}
			scores.put(category, score);
		}
		// Log-sum-exp: the raw scores are far below what exp() can represent.
		double max = scores.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
		double sum = scores.values().stream().mapToDouble(s -> Math.exp(s - max)).sum();
		List<Prediction> predictions = new ArrayList<>();
		scores.forEach((c, s) -> predictions.add(new Prediction(c, Math.exp(s - max) / sum)));
		predictions.sort(Comparator.comparingDouble(Prediction::probability).reversed());
		return predictions.subList(0, Math.min(k, predictions.size()));
	}

	static List<String> tokens(String text) {
		return TextNormaliser.words(TextNormaliser.splitLettersFromDigits(TextNormaliser.normalise(text)));
	}
}

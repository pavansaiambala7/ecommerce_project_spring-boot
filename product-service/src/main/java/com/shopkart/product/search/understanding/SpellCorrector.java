package com.shopkart.product.search.understanding;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Corrects a misspelt word to the catalogue's own vocabulary, SymSpell style.
 *
 * <p>Symmetric delete: every vocabulary word is indexed under each string
 * reachable by deleting up to two of its letters, and a typed word is looked up
 * under its own deletes. Two strings within edit distance two share a delete,
 * so the candidates come from a few hash lookups instead of comparing the word
 * with every term in the catalogue - which is what keeps correction inside a
 * suggestion request's few milliseconds. Each candidate is then checked with
 * the real Damerau-Levenshtein distance, and the most frequent of the closest
 * wins: "samsng" could be several things, but the catalogue sells far more
 * Samsung than anything else one edit away.
 *
 * <p>What is never corrected: a word the vocabulary already has, a protected
 * word (brands, synonym terms, ordinary English - see {@link EnglishWords}),
 * anything containing a digit (a model number like "g15" is not a typo of
 * "g5"), and words of three letters or fewer, where two edits reach almost
 * anything. Words of six letters or fewer get one edit, not two: two edits
 * turn most short words into some other word ("diwali" into "wali", "cheer"
 * into "chair"), which is far more often a wrong guess than a typo fixed.
 */
public final class SpellCorrector {

	public static final int MAX_DISTANCE = 2;
	private static final int MIN_LENGTH = 4;
	private static final int ONE_EDIT_UP_TO_LENGTH = 6;

	private final Map<String, Integer> frequencies;
	private final Map<String, List<String>> deletes = new HashMap<>();
	private final Set<String> protectedWords;

	/**
	 * @param frequencies    vocabulary word to how often the catalogue uses it
	 * @param protectedWords words that are right as typed even if rare, such as
	 *                       brand names and synonym terms
	 */
	public SpellCorrector(Map<String, Integer> frequencies, Set<String> protectedWords) {
		this.frequencies = Map.copyOf(frequencies);
		this.protectedWords = Set.copyOf(protectedWords);
		Map<String, Set<String>> index = new HashMap<>();
		for (String word : frequencies.keySet()) {
			for (String d : deletesOf(word, MAX_DISTANCE)) {
				index.computeIfAbsent(d, k -> new HashSet<>()).add(word);
			}
		}
		index.forEach((k, v) -> deletes.put(k, List.copyOf(v)));
	}

	public boolean knows(String word) {
		return frequencies.containsKey(word) || protectedWords.contains(word);
	}

	/** The correction for one word, or the word itself when it needs none or has none. */
	public String correct(String word) {
		if (word.length() < MIN_LENGTH || knows(word) || TextNormaliser.hasDigit(word)) {
			return word;
		}
		int allowed = word.length() <= ONE_EDIT_UP_TO_LENGTH ? 1 : MAX_DISTANCE;
		String best = word;
		int bestDistance = allowed + 1;
		int bestFrequency = -1;
		for (String d : deletesOf(word, allowed)) {
			for (String candidate : deletes.getOrDefault(d, List.of())) {
				int distance = distance(word, candidate);
				if (distance > allowed) {
					continue;
				}
				int frequency = frequencies.get(candidate);
				if (distance < bestDistance || (distance == bestDistance && frequency > bestFrequency)) {
					best = candidate;
					bestDistance = distance;
					bestFrequency = frequency;
				}
			}
		}
		return best;
	}

	/** The word and every string reachable from it by deleting up to {@code max} letters. */
	static Set<String> deletesOf(String word, int max) {
		Set<String> result = new HashSet<>();
		result.add(word);
		Set<String> frontier = Set.of(word);
		for (int round = 0; round < max; round++) {
			Set<String> next = new HashSet<>();
			for (String w : frontier) {
				for (int i = 0; i < w.length(); i++) {
					String shorter = w.substring(0, i) + w.substring(i + 1);
					if (result.add(shorter)) {
						next.add(shorter);
					}
				}
			}
			frontier = next;
		}
		return result;
	}

	/**
	 * Damerau-Levenshtein distance, restricted form (optimal string alignment):
	 * insertions, deletions, substitutions, and swaps of two adjacent letters -
	 * "laptpo" is one edit from "laptop", not two.
	 */
	static int distance(String a, String b) {
		int[][] d = new int[a.length() + 1][b.length() + 1];
		for (int i = 0; i <= a.length(); i++) {
			d[i][0] = i;
		}
		for (int j = 0; j <= b.length(); j++) {
			d[0][j] = j;
		}
		for (int i = 1; i <= a.length(); i++) {
			for (int j = 1; j <= b.length(); j++) {
				int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
				d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
				if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
					d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
				}
			}
		}
		return d[a.length()][b.length()];
	}
}

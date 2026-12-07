package com.shopkart.product.search.understanding;

import java.math.BigDecimal;
import java.util.List;

/**
 * A query after understanding: what to match, what to filter on, and why.
 *
 * @param original     exactly what was typed
 * @param cleaned      normalised (NFKC, lower case, single spaces)
 * @param corrected    the free text after attribute removal and spelling
 *                     correction; what the keyword and trigram lists match
 * @param correction   the corrected query to show as "Showing results for",
 *                     or null when nothing was corrected
 * @param terms        one entry per word of {@code corrected}: the word first,
 *                     then its synonyms. The keyword list requires one
 *                     alternative of every word
 * @param codeForms    words that contain digits, as typed ("iphone15") and
 *                     split ("iphone 15"); product names use both
 * @param embedText    what the vector list embeds: the corrected text plus
 *                     synonyms, so "chappal" reaches an English-only model as
 *                     "chappal sandals slippers flip flops"
 * @param predicted    the classifier's top categories, most likely first
 * @param rules        every rule that fired, in order, for debugging
 */
public record ParsedQuery(String original, String cleaned, String corrected, String correction,
		List<List<String>> terms, List<String> codeForms, String embedText, Filters filters,
		List<CategoryClassifier.Prediction> predicted, List<String> rules) {

	/**
	 * Constraints from the text. Price, brand and category are applied as
	 * filters; colour, gender and size narrow the results only when something
	 * survives them (see CatalogueSearchService).
	 */
	public record Filters(BigDecimal minPrice, BigDecimal maxPrice, String brand, Integer categoryId,
			String colour, String gender, String size) {

		public static Filters none() {
			return new Filters(null, null, null, null, null, null, null);
		}

		public boolean hasSoft() {
			return colour != null || gender != null || size != null;
		}
	}

	/** True when understanding left no free text: the query was all filters ("laptops under 50000"). */
	public boolean filtersOnly() {
		return corrected.isBlank();
	}
}

package com.shopkart.product.search.understanding;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pulls structured constraints out of free text: "black running shoes under 2k"
 * becomes the words "running shoes", a colour and a maximum price.
 *
 * <p>Each attribute removes the words it matched, because they mean something
 * only as a constraint. Left in, "under 2000" asks full-text search for a
 * product containing the word "2000", and the vector side for products about
 * "under".
 */
public final class AttributeExtractor {

	/** Everything the extractor recognised, plus the text that is left over. */
	public record Extraction(String remainder, BigDecimal minPrice, BigDecimal maxPrice, String colour,
			String gender, String size, String brand, Integer categoryId, List<String> rules) {
	}

	private static final String AMOUNT = "(?:₹|rs\\.?|inr)?\\s*(\\d[\\d,]*(?:\\.\\d+)?)\\s*(k)?(?:\\s*(?:rs|rupees|inr))?";
	private static final Pattern BETWEEN = Pattern.compile(
			"\\b(?:between|from)\\s+" + AMOUNT + "\\s*(?:and|to|-)\\s*" + AMOUNT + "\\b");
	private static final Pattern MAX = Pattern.compile(
			"(?:\\b(?:under|below|less than|within|upto|up to|max|maximum|not more than)|<)\\s*" + AMOUNT + "\\b");
	private static final Pattern MIN = Pattern.compile(
			"(?:\\b(?:above|over|more than|min|minimum|at least|starting)|>)\\s*" + AMOUNT + "\\b");

	/**
	 * Colours as product names in this catalogue spell them. Multi-word colours
	 * come first so "navy blue" is not read as "blue".
	 */
	private static final List<String> COLOURS = List.of("navy blue", "sky blue", "olive green", "emerald green",
			"rani pink", "off white", "mustard yellow", "space grey", "shadow black", "black", "white", "blue",
			"navy", "red", "green", "grey", "gray", "pink", "beige", "yellow", "orange", "brown", "maroon", "purple",
			"olive", "peach", "lavender", "silver", "gold", "teal", "tan", "charcoal", "cream", "violet");

	private static final Map<String, String> GENDERS = new LinkedHashMap<>();
	static {
		for (String w : List.of("men's", "mens", "men", "man", "male", "gents", "boys", "boy")) {
			GENDERS.put(w, "men");
		}
		for (String w : List.of("women's", "womens", "women", "woman", "female", "ladies", "girls", "girl")) {
			GENDERS.put(w, "women");
		}
		for (String w : List.of("kids", "kid", "children", "child")) {
			GENDERS.put(w, "kids");
		}
		GENDERS.put("unisex", "unisex");
	}

	/** Explicit sizes: "size 9", "uk 8", "xl". A bare "s", "m" or "l" is too ambiguous to take. */
	private static final Pattern SIZE = Pattern.compile(
			"\\b(?:size\\s+(xxs|xs|s|m|l|xl|xxl|xxxl|\\d{1,2})|uk\\s*(\\d{1,2})|(xxs|xs|xl|xxl|xxxl))\\b");

	private static final List<Map.Entry<Pattern, String>> COLOUR_PATTERNS = COLOURS.stream()
			.map(c -> Map.entry(wordPattern(c), c.equals("gray") ? "grey" : c))
			.toList();
	private static final List<Map.Entry<Pattern, String>> GENDER_PATTERNS = GENDERS.entrySet().stream()
			.map(g -> Map.entry(Pattern.compile("(?:\\bfor\\s+)?\\b" + Pattern.quote(g.getKey()) + "\\b"),
					g.getValue()))
			.toList();

	/** Brand patterns, longest brand first, so "red chief" is tried before "red". Compiled once per catalogue. */
	private final List<Map.Entry<Pattern, String>> brandPatterns;
	private final Map<String, Integer> categories;

	/**
	 * @param brands     lower-case brand to the brand as stored
	 * @param categories lower-case category name, and simple singular/plural
	 *                   variants of it, to the category id
	 */
	public AttributeExtractor(Map<String, String> brands, Map<String, Integer> categories) {
		this.brandPatterns = byLengthDescending(brands.keySet()).stream()
				.map(b -> Map.entry(wordPattern(b), brands.get(b)))
				.toList();
		this.categories = Map.copyOf(categories);
	}

	private static Pattern wordPattern(String phrase) {
		return Pattern.compile("\\b" + Pattern.quote(phrase) + "\\b");
	}

	public Extraction extract(String normalised) {
		String text = " " + normalised + " ";
		List<String> rules = new ArrayList<>();
		BigDecimal min = null;
		BigDecimal max = null;

		Matcher between = BETWEEN.matcher(text);
		if (between.find()) {
			BigDecimal a = amount(between.group(1), between.group(2));
			BigDecimal b = amount(between.group(3), between.group(4));
			min = a.min(b);
			max = a.max(b);
			text = cut(text, between);
			rules.add("price:between");
		}
		Matcher under = MAX.matcher(text);
		if (max == null && under.find()) {
			max = amount(under.group(1), under.group(2));
			text = cut(text, under);
			rules.add("price:max");
		}
		Matcher over = MIN.matcher(text);
		if (min == null && over.find()) {
			min = amount(over.group(1), over.group(2));
			text = cut(text, over);
			rules.add("price:min");
		}

		// Brands before colours: "red chief" is a brand, not the colour red.
		String brand = null;
		for (Map.Entry<Pattern, String> b : brandPatterns) {
			Matcher m = b.getKey().matcher(text);
			if (m.find()) {
				brand = b.getValue();
				text = cut(text, m);
				rules.add("brand:" + brand);
				break;
			}
		}

		String colour = null;
		for (Map.Entry<Pattern, String> c : COLOUR_PATTERNS) {
			Matcher m = c.getKey().matcher(text);
			if (m.find()) {
				colour = c.getValue();
				text = cut(text, m);
				rules.add("colour:" + colour);
				break;
			}
		}

		String size = null;
		Matcher sizeMatch = SIZE.matcher(text);
		if (sizeMatch.find()) {
			size = sizeMatch.group(1) != null ? sizeMatch.group(1)
					: sizeMatch.group(2) != null ? sizeMatch.group(2) : sizeMatch.group(3);
			text = cut(text, sizeMatch);
			rules.add("size:" + size);
		}

		String gender = null;
		for (Map.Entry<Pattern, String> g : GENDER_PATTERNS) {
			Matcher m = g.getKey().matcher(text);
			if (m.find()) {
				gender = g.getValue();
				text = cut(text, m);
				rules.add("gender:" + gender);
				break;
			}
		}

		// A category is taken only when it is all that is left: "laptop under
		// 50000" is a laptop search, but "laptop bag" is a bag, and filtering it
		// to laptops would find nothing.
		Integer categoryId = null;
		String rest = text.strip().replaceAll("\\s+", " ");
		if (categories.containsKey(rest)) {
			categoryId = categories.get(rest);
			rules.add("category:" + rest);
			text = " ";
		}

		return new Extraction(text.strip().replaceAll("\\s+", " "), min, max, colour, gender, size, brand,
				categoryId, rules);
	}

	private static String cut(String text, Matcher m) {
		return text.substring(0, m.start()) + " " + text.substring(m.end());
	}

	private static BigDecimal amount(String digits, String thousands) {
		BigDecimal value = new BigDecimal(digits.replace(",", ""));
		return thousands != null ? value.multiply(BigDecimal.valueOf(1000)) : value;
	}

	private static List<String> byLengthDescending(java.util.Collection<String> words) {
		List<String> sorted = new ArrayList<>(words);
		sorted.sort(Comparator.comparingInt(String::length).reversed());
		return sorted;
	}
}

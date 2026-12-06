package com.shopkart.product.search.understanding;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The first step of query understanding: one canonical spelling of whatever was
 * typed.
 *
 * <p>NFKC folds the many ways a phone keyboard can produce "the same" text -
 * full-width digits, ligatures, a non-breaking space - into one, so "ｉｐｈｏｎｅ１５"
 * and "iphone15" are the same query. Lower case and single spaces follow.
 */
public final class TextNormaliser {

	private static final Pattern WHITESPACE = Pattern.compile("\\s+");
	private static final Pattern LETTER_DIGIT = Pattern.compile("(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})");
	private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+(?:[.'][\\p{L}\\p{N}]+)*");

	private TextNormaliser() {
	}

	/** NFKC, lower case, whitespace collapsed and trimmed. Null becomes empty. */
	public static String normalise(String raw) {
		if (raw == null) {
			return "";
		}
		String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
		return WHITESPACE.matcher(text).replaceAll(" ").strip();
	}

	/**
	 * Letters split from digits: "iphone15" becomes "iphone 15", "35ah" becomes
	 * "35 ah". Product names write model numbers both ways, so the search tries
	 * both - this form and the original - rather than choosing one.
	 */
	public static String splitLettersFromDigits(String text) {
		return LETTER_DIGIT.matcher(text).replaceAll(" ");
	}

	/** Words in order: runs of letters and digits, keeping "1.2" and "levi's" whole. */
	public static List<String> words(String text) {
		List<String> words = new ArrayList<>();
		var m = WORD.matcher(text);
		while (m.find()) {
			words.add(m.group());
		}
		return words;
	}

	public static boolean hasDigit(String word) {
		for (int i = 0; i < word.length(); i++) {
			if (Character.isDigit(word.charAt(i))) {
				return true;
			}
		}
		return false;
	}
}

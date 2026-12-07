package com.shopkart.product.search.understanding;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Ordinary English words, which spelling correction must leave alone.
 *
 * <p>The catalogue's own vocabulary is not enough to tell a typo from a word:
 * "ticket", "washing" and "keep" appear in no product, so the corrector turned
 * them into "cricket", "lasting" and "deep" - and "airline ticket", which
 * should find nothing, found cricket gear. A word a shopper spelt correctly is
 * one that English has, whether or not the shop sells it.
 *
 * <p>The list is the whole-word entries of the bge-small tokenizer's WordPiece
 * vocabulary (about 21,700 of its 30,522 entries), built from English
 * Wikipedia and books. It ships inside the bge jar, which is on the classpath
 * whichever model is configured, so there is nothing to download or keep up to
 * date. Measured on the judged queries: every typo in them ("samsng",
 * "headfone", "guitr", "sneekers") is absent from it, and every misfired
 * correction was present.
 */
public final class EnglishWords {

	private static final Logger log = LoggerFactory.getLogger(EnglishWords.class);

	private static final String RESOURCE = "/bge-small-en-v1.5-q-tokenizer.json";
	private static final Pattern WHOLE_WORD = Pattern.compile("[a-z]{2,}");

	private static volatile Set<String> words;

	private EnglishWords() {
	}

	public static Set<String> get() {
		Set<String> w = words;
		if (w == null) {
			synchronized (EnglishWords.class) {
				if (words == null) {
					words = load();
				}
				w = words;
			}
		}
		return w;
	}

	private static Set<String> load() {
		try (InputStream in = EnglishWords.class.getResourceAsStream(RESOURCE)) {
			if (in == null) {
				log.warn("{} not on the classpath: spelling correction runs without an English word list",
						RESOURCE);
				return Set.of();
			}
			JsonNode vocab = new ObjectMapper().readTree(in).path("model").path("vocab");
			Set<String> result = new HashSet<>();
			vocab.fieldNames().forEachRemaining(token -> {
				// "##ing" is a word piece, not a word; "[CLS]" is a control token.
				if (WHOLE_WORD.matcher(token).matches()) {
					result.add(token);
				}
			});
			return Set.copyOf(result);
		} catch (IOException e) {
			log.warn("Could not read the English word list: {}", e.getMessage());
			return Set.of();
		}
	}
}

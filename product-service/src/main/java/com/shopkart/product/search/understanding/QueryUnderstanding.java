package com.shopkart.product.search.understanding;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.shopkart.product.dto.CatalogueQuery;

/**
 * Turns what a shopper typed into a {@link ParsedQuery}, in a fixed order:
 * normalise, extract attributes, correct spelling, add synonyms, predict the
 * department.
 *
 * <p>The order matters. Attributes come out before spelling, or "under" and
 * "10000" would be "corrected"; spelling comes before synonyms, or "chapal"
 * would never reach "chappal" and its sandals.
 *
 * <p>Everything it consults - brands, departments, the vocabulary, the
 * classifier - is derived from the catalogue and rebuilt by {@link #refresh()}
 * at startup and after an import, then swapped in whole, so a search never sees
 * half of an old model and half of a new one.
 */
@Service
public class QueryUnderstanding {

	private static final Logger log = LoggerFactory.getLogger(QueryUnderstanding.class);

	/**
	 * Words that carry no product meaning. Dropped before the keyword list falls
	 * back from all-words to any-word, so "best phone for gaming" does not match
	 * every product described as the best anything.
	 */
	public static final Set<String> FILLER = Set.of("need", "needs", "best", "good", "buy", "want", "something",
			"some", "for", "a", "an", "the", "to", "i", "me", "my", "please", "show", "looking", "find", "with", "of",
			"and", "in", "on", "new", "nice", "top", "cheap", "online");

	private record Model(AttributeExtractor extractor, SpellCorrector speller, CategoryClassifier classifier,
			Map<Integer, String> categoryNames) {
	}

	private final JdbcTemplate jdbc;
	private final SynonymService synonyms;
	private volatile Model model;

	public QueryUnderstanding(JdbcTemplate jdbc, SynonymService synonyms) {
		this.jdbc = jdbc;
		this.synonyms = synonyms;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onStartup() {
		refresh();
	}

	/**
	 * Catches products added or edited one at a time between imports (an import
	 * refreshes at once), on the same schedule as the search suggestions.
	 */
	@Scheduled(fixedDelayString = "${app.search.suggestion-refresh-ms:900000}",
			initialDelayString = "${app.search.suggestion-refresh-ms:900000}")
	public void scheduledRefresh() {
		try {
			refresh();
		} catch (RuntimeException e) {
			log.warn("Scheduled query-understanding refresh failed, keeping the previous model: {}", e.getMessage());
		}
	}

	/** Rebuilds the dictionaries, the spelling vocabulary and the classifier from the catalogue. */
	public synchronized void refresh() {
		long start = System.currentTimeMillis();
		synonyms.reload();

		Map<String, String> brands = new HashMap<>();
		jdbc.query("SELECT DISTINCT brand FROM product WHERE brand IS NOT NULL AND brand <> ''", rs -> {
			String b = rs.getString(1);
			brands.put(TextNormaliser.normalise(b), b);
		});

		Map<String, Integer> categories = new HashMap<>();
		Map<Integer, String> categoryNames = new HashMap<>();
		jdbc.query("SELECT category_id, name FROM category", rs -> {
			int id = rs.getInt(1);
			String name = TextNormaliser.normalise(rs.getString(2));
			categoryNames.put(id, rs.getString(2));
			for (String form : forms(name)) {
				categories.putIfAbsent(form, id);
			}
		});

		// Vocabulary: every word of every product name, brand, description and
		// department, counted by how many products use it. Descriptions count so
		// that ordinary words a shopper uses ("keep", "hot") are known and left
		// alone rather than "corrected" to the nearest product word.
		Map<String, Integer> frequencies = new HashMap<>();
		List<Map.Entry<Integer, String>> titles = new ArrayList<>();
		jdbc.query("SELECT p.category_id, p.name, p.brand, p.description FROM product p "
				+ "WHERE p.category_id IS NOT NULL", rs -> {
			String name = rs.getString(2);
			titles.add(Map.entry(rs.getInt(1), name));
			Set<String> seen = new HashSet<>(TextNormaliser.words(TextNormaliser.normalise(name)));
			if (rs.getString(3) != null) {
				seen.addAll(TextNormaliser.words(TextNormaliser.normalise(rs.getString(3))));
			}
			if (rs.getString(4) != null) {
				seen.addAll(TextNormaliser.words(TextNormaliser.normalise(rs.getString(4))));
			}
			for (String w : seen) {
				if (!TextNormaliser.hasDigit(w)) {
					frequencies.merge(w, 1, Integer::sum);
				}
			}
		});
		for (String c : categories.keySet()) {
			for (String w : TextNormaliser.words(c)) {
				frequencies.merge(w, 1, Integer::sum);
			}
		}

		Set<String> protectedWords = new HashSet<>();
		brands.keySet().forEach(b -> protectedWords.addAll(TextNormaliser.words(b)));
		synonyms.knownTerms().forEach(t -> protectedWords.addAll(TextNormaliser.words(t)));
		protectedWords.addAll(FILLER);
		protectedWords.addAll(EnglishWords.get());

		model = new Model(new AttributeExtractor(brands, categories),
				new SpellCorrector(frequencies, protectedWords), CategoryClassifier.train(titles), categoryNames);
		log.info("Query understanding rebuilt: {} brands, {} words, {} titles in {} ms", brands.size(),
				frequencies.size(), titles.size(), System.currentTimeMillis() - start);
	}

	/**
	 * @param explicit the filters the shopper set in the UI; they always win
	 *                 over the same filter read from the text
	 */
	public ParsedQuery parse(String raw, CatalogueQuery explicit) {
		Model m = model;
		if (m == null) {
			refresh();
			m = model;
		}
		List<String> rules = new ArrayList<>();
		String cleaned = TextNormaliser.normalise(raw);

		AttributeExtractor.Extraction x = m.extractor().extract(cleaned);
		rules.addAll(x.rules());

		// Spelling, word by word. Codes and known words pass through untouched.
		List<String> words = TextNormaliser.words(x.remainder());
		List<String> corrected = new ArrayList<>(words.size());
		boolean changed = false;
		for (String w : words) {
			String c = m.speller().correct(w);
			if (!c.equals(w)) {
				rules.add("spell:" + w + "->" + c);
				changed = true;
			}
			corrected.add(c);
		}
		String correctedText = String.join(" ", corrected);

		// Synonyms: a two-word synonym term ("flip flops") is matched as a phrase
		// before its single words.
		List<List<String>> terms = new ArrayList<>();
		Set<String> embedExtras = new LinkedHashSet<>();
		for (int i = 0; i < corrected.size(); i++) {
			String w = corrected.get(i);
			if (i + 1 < corrected.size() && !synonyms.expand(w + " " + corrected.get(i + 1)).isEmpty()) {
				w = w + " " + corrected.get(i + 1);
				i++;
			}
			List<String> alternatives = new ArrayList<>();
			alternatives.add(w);
			for (String s : synonyms.expand(w)) {
				alternatives.add(s);
				embedExtras.add(s);
			}
			if (alternatives.size() > 1) {
				rules.add("synonym:" + w + "->" + String.join("|", alternatives.subList(1, alternatives.size())));
			}
			terms.add(alternatives);
		}

		List<String> codeForms = new ArrayList<>();
		for (String w : TextNormaliser.words(cleaned)) {
			if (TextNormaliser.hasDigit(w) && w.chars().anyMatch(Character::isLetter)) {
				codeForms.add(w);
				codeForms.add(TextNormaliser.splitLettersFromDigits(w));
			}
		}

		String embedText = (TextNormaliser.splitLettersFromDigits(correctedText) + " " + String.join(" ", embedExtras))
				.strip();

		List<CategoryClassifier.Prediction> predicted = correctedText.isBlank()
				? List.of()
				: m.classifier().predict(correctedText, 3);
		if (!predicted.isEmpty()) {
			rules.add(String.format(java.util.Locale.ROOT, "category-guess:%s=%.2f",
					m.categoryNames().get(predicted.get(0).categoryId()), predicted.get(0).probability()));
		}

		ParsedQuery.Filters filters = new ParsedQuery.Filters(
				explicit != null && explicit.getMinPrice() != null ? explicit.getMinPrice() : x.minPrice(),
				explicit != null && explicit.getMaxPrice() != null ? explicit.getMaxPrice() : x.maxPrice(),
				explicit != null && explicit.getBrand() != null ? explicit.getBrand() : x.brand(),
				explicit != null && explicit.getCategoryId() != null ? explicit.getCategoryId() : x.categoryId(),
				x.colour(), x.gender(), x.size());

		return new ParsedQuery(raw, cleaned, correctedText, changed ? correctedText : null, terms, codeForms,
				embedText.isBlank() ? cleaned : embedText, filters, predicted, rules);
	}

	public String categoryName(int id) {
		Model m = model;
		return m == null ? null : m.categoryNames().get(id);
	}

	/** A department name and its obvious variants: "laptops" also as "laptop", "video games" as "video game". */
	static Set<String> forms(String name) {
		Set<String> forms = new LinkedHashSet<>();
		forms.add(name);
		if (name.endsWith("s") && !name.endsWith("ss")) {
			forms.add(name.substring(0, name.length() - 1));
		} else {
			forms.add(name + "s");
		}
		return forms;
	}
}

package com.shopkart.product.search.understanding;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Words a shopper uses that the catalogue does not: "chappal" for sandals,
 * "mobile" for phone, "tee" for t-shirt.
 *
 * <p>Kept in the {@code search_synonym} table rather than in code, so an
 * administrator can add the one that the zero-result report shows is missing
 * without a deploy. A one-way entry expands only its term ("chappal" finds
 * sandals; "sandals" does not find everything called chappal); a two-way entry
 * expands both directions.
 */
@Service
public class SynonymService {

	public record Synonym(String term, String synonym, boolean twoWay) {
	}

	private final JdbcTemplate jdbc;
	private volatile Map<String, List<String>> expansions = Map.of();

	public SynonymService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** The equivalents of one word or phrase, not including itself. */
	public List<String> expand(String term) {
		return expansions.getOrDefault(term, List.of());
	}

	public Set<String> knownTerms() {
		return expansions.keySet();
	}

	public void reload() {
		Map<String, Set<String>> map = new HashMap<>();
		for (Synonym s : list()) {
			map.computeIfAbsent(s.term(), k -> new LinkedHashSet<>()).add(s.synonym());
			if (s.twoWay()) {
				map.computeIfAbsent(s.synonym(), k -> new LinkedHashSet<>()).add(s.term());
			}
		}
		Map<String, List<String>> frozen = new HashMap<>();
		map.forEach((k, v) -> frozen.put(k, List.copyOf(v)));
		expansions = Map.copyOf(frozen);
	}

	@Transactional(readOnly = true)
	public List<Synonym> list() {
		return jdbc.query("SELECT term, synonym, two_way FROM search_synonym ORDER BY term, synonym",
				(rs, n) -> new Synonym(rs.getString(1), rs.getString(2), rs.getBoolean(3)));
	}

	/** Adds equivalents for a term; existing pairs are updated in place. Takes effect at once. */
	@Transactional
	public List<Synonym> add(String term, List<String> synonyms, boolean twoWay) {
		String t = TextNormaliser.normalise(term);
		List<Object[]> rows = new ArrayList<>();
		for (String s : synonyms) {
			String n = TextNormaliser.normalise(s);
			if (!n.isEmpty() && !n.equals(t)) {
				rows.add(new Object[] { t, n, twoWay });
			}
		}
		jdbc.batchUpdate("""
				INSERT INTO search_synonym (term, synonym, two_way) VALUES (?, ?, ?)
				ON CONFLICT (term, synonym) DO UPDATE SET two_way = EXCLUDED.two_way""", rows);
		reload();
		return list().stream().filter(s -> s.term().equals(t)).toList();
	}

	/** @return how many rows were removed: 0 or 1 */
	@Transactional
	public int remove(String term, String synonym) {
		int removed = jdbc.update("DELETE FROM search_synonym WHERE term = ? AND synonym = ?",
				TextNormaliser.normalise(term), TextNormaliser.normalise(synonym));
		reload();
		return removed;
	}
}

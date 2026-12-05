package com.shopkart.product.search.eval;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * One query from {@code search-eval/queries.json} with its graded judgments.
 *
 * @param judgments external_id to grade: 3 exact, 2 good, 1 acceptable;
 *                  anything unlisted is not relevant
 */
record JudgedQuery(String id, String query, String type, String split, Map<String, Integer> judgments) {

	static final String RESOURCE = "/search-eval/queries.json";

	boolean expectsNothing() {
		return "null".equals(type);
	}

	int grade(String externalId) {
		return externalId == null ? 0 : judgments.getOrDefault(externalId, 0);
	}

	static List<JudgedQuery> load() throws IOException {
		try (InputStream in = JudgedQuery.class.getResourceAsStream(RESOURCE)) {
			if (in == null) {
				throw new IllegalStateException(RESOURCE + " is missing; run tools/draft_judgments.py");
			}
			JsonNode root = new ObjectMapper().readTree(in);
			List<JudgedQuery> queries = new ArrayList<>();
			for (JsonNode q : root.get("queries")) {
				Map<String, Integer> judgments = new java.util.LinkedHashMap<>();
				q.get("judgments").fields().forEachRemaining(e -> judgments.put(e.getKey(), e.getValue().asInt()));
				queries.add(new JudgedQuery(q.get("id").asText(), q.get("query").asText(), q.get("type").asText(),
						q.get("split").asText(), Map.copyOf(judgments)));
			}
			return queries;
		}
	}
}

package com.shopkart.product.search.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.support.PostgresTestBase;

/** Search events end to end: the search's id, the storefront's report, what is kept and for how long. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SearchEventIntegrationTest extends PostgresTestBase {

	private final MockMvc mockMvc;
	private final SearchEventService events;
	private final JdbcTemplate jdbc;
	private final ObjectMapper json = new ObjectMapper();

	SearchEventIntegrationTest(MockMvc mockMvc, SearchEventService events, JdbcTemplate jdbc) {
		this.mockMvc = mockMvc;
		this.events = events;
		this.jdbc = jdbc;
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM search_event");
	}

	private String search(String q) throws Exception {
		String body = mockMvc.perform(get("/api/products/search").param("q", q).param("session", "test-session"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		JsonNode data = json.readTree(body).path("data");
		assertNotNull(data.path("searchId").textValue(), "every text search has an id");
		return data.path("searchId").textValue();
	}

	private void report(String searchId, String type, int productId) throws Exception {
		mockMvc.perform(post("/api/search/events").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("session", "test-session", "events",
						List.of(Map.of("searchId", searchId, "type", type, "productId", productId, "position", 0))))))
				.andExpect(status().isAccepted());
	}

	private int count(String type) {
		return jdbc.queryForObject("SELECT count(*) FROM search_event WHERE type = ?", Integer.class, type);
	}

	@Test
	void aSearchAndItsClickAreRecordedTogether() throws Exception {
		String searchId = search("apple");
		report(searchId, "click", 3);
		events.flush();

		assertEquals(1, count("search"));
		assertEquals(1, count("click"));
		assertEquals("test-session", jdbc.queryForObject(
				"SELECT session_id FROM search_event WHERE type = 'click'", String.class));
	}

	@Test
	void aClickForASearchThatNeverHappenedIsDropped() throws Exception {
		report(UUID.randomUUID().toString(), "click", 3);
		events.flush();

		assertEquals(0, count("click"), "the endpoint is public: made-up clicks must not count");
	}

	@Test
	void anUnknownEventTypeIsRefused() throws Exception {
		mockMvc.perform(post("/api/search/events").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("events",
						List.of(Map.of("searchId", UUID.randomUUID().toString(), "type", "purchase", "productId", 1))))))
				.andExpect(status().isBadRequest());
	}

	@Test
	void eventsOlderThan180DaysAreDeleted() {
		jdbc.update("""
				INSERT INTO search_event (search_id, type, query, results, created_at)
				VALUES (gen_random_uuid(), 'search', 'old', 1, CURRENT_TIMESTAMP - interval '181 days'),
				       (gen_random_uuid(), 'search', 'recent', 1, CURRENT_TIMESTAMP - interval '179 days')""");

		assertEquals(1, events.deleteExpired());
		assertEquals(List.of("recent"), jdbc.queryForList("SELECT query FROM search_event", String.class));
	}

	@Test
	@SuppressWarnings("unchecked")
	void healthReportsRatesPerSearch() throws Exception {
		String clicked = search("apple");
		search("banana");
		search("zzzqqqx");
		report(clicked, "click", 3);
		report(clicked, "click", 4); // two clicks, still one search clicked
		events.flush();

		Map<String, Object> health = events.health(24);
		Map<String, Object> control = ((List<Map<String, Object>>) health.get("variants")).get(0);

		assertEquals("control", control.get("variant"));
		assertEquals(3L, control.get("searches"));
		assertEquals(1.0 / 3, (Double) control.get("clickThroughRate"), 1e-9);
		List<Map<String, Object>> zero = (List<Map<String, Object>>) health.get("topZeroResultQueries");
		assertEquals("zzzqqqx", zero.get(0).get("query"));
	}
}

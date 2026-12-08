package com.shopkart.product;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.shopkart.support.PostgresTestBase;
import com.shopkart.support.WithMockAppUser;

/**
 * The authorization matrix for the REST API.
 *
 * <p>This is the test that would have caught the original defect: every
 * {@code /api/**} path was {@code permitAll()}, so an anonymous caller could
 * read the user table, change any password, and mutate the catalogue.
 *
 * <p>Runs the real filter chain - no {@code addFilters = false} - because the
 * behaviour under test lives in the filters. These are the catalogue rows of the
 * authorization matrix.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiAuthorizationTest extends PostgresTestBase {

	private final MockMvc mockMvc;

	ApiAuthorizationTest(MockMvc mockMvc) {
		this.mockMvc = mockMvc;
	}

	// ---------------------------------------------------------------------
	// Anonymous callers
	// ---------------------------------------------------------------------

	@Test
	void anonymous_cannotCreateProducts() throws Exception {
		mockMvc.perform(post("/api/products")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"x\",\"price\":\"1.00\",\"categoryId\":1}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotDeleteProducts() throws Exception {
		mockMvc.perform(delete("/api/products/1"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotTriggerReindex() throws Exception {
		mockMvc.perform(post("/api/search/reindex"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotUseTheChatAssistant() throws Exception {
		mockMvc.perform(post("/api/chat")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"hello\"}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotImportTheCatalogue() throws Exception {
		mockMvc.perform(post("/api/admin/catalogue/import")
				.contentType("text/csv")
				.content("external_id,name,price,category_name\n"))
				.andExpect(status().isUnauthorized());
	}

	/**
	 * The landing page, department menu and typeahead are public, and run real
	 * SQL here - the suggestion view and department tree from V14 included.
	 */
	@Test
	void anonymous_mayLoadTheLandingPageDepartmentsAndSuggestions() throws Exception {
		mockMvc.perform(get("/api/storefront/home"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));
		mockMvc.perform(get("/api/categories/tree"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[?(@.name == 'Grocery')].children").exists());
		mockMvc.perform(get("/api/products/suggest").param("q", "app"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[?(@.text == 'apples')]").exists());
	}

	/** The catalogue is intentionally public. */
	@Test
	void anonymous_mayBrowseProducts() throws Exception {
		mockMvc.perform(get("/api/products"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));
	}

	/**
	 * The storefront keeps sending whatever token it holds. On a public path an
	 * expired or broken one is ignored rather than turning browsing into a 401.
	 */
	@Test
	void anInvalidTokenIsIgnoredOnPublicPaths() throws Exception {
		mockMvc.perform(get("/api/products").header("Authorization", "Bearer not-a-token"))
				.andExpect(status().isOk());
	}

	@Test
	void anInvalidTokenIsRefusedElsewhere() throws Exception {
		mockMvc.perform(post("/api/chat").header("Authorization", "Bearer not-a-token")
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.success").value(false));
	}

	// ---------------------------------------------------------------------
	// Ordinary authenticated users
	// ---------------------------------------------------------------------

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotImportTheCatalogue() throws Exception {
		mockMvc.perform(post("/api/admin/catalogue/import")
				.contentType("text/csv")
				.content("external_id,name,price,category_name\n"))
				.andExpect(status().isForbidden());
	}

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotCreateProducts() throws Exception {
		mockMvc.perform(post("/api/products")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"x\",\"price\":\"1.00\",\"categoryId\":1,\"quantity\":1,\"weight\":1}"))
				.andExpect(status().isForbidden());
	}

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotDeleteProducts() throws Exception {
		mockMvc.perform(delete("/api/products/1"))
				.andExpect(status().isForbidden());
	}

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotTriggerReindex() throws Exception {
		mockMvc.perform(post("/api/search/reindex"))
				.andExpect(status().isForbidden());
	}

	// ---------------------------------------------------------------------
	// Search synonyms: what every shopper's query is rewritten with
	// ---------------------------------------------------------------------

	@Test
	void anonymous_hasNoRecentSearches() throws Exception {
		mockMvc.perform(get("/api/search/recent"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(post("/api/search/recent").contentType(MediaType.APPLICATION_JSON)
				.content("{\"q\":\"x\"}"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(delete("/api/search/recent"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_mayReportWhatTheyDidWithSearchResults() throws Exception {
		mockMvc.perform(post("/api/search/events").contentType(MediaType.APPLICATION_JSON)
				.content("{\"events\":[]}"))
				.andExpect(status().isAccepted());
	}

	@Test
	void anonymous_cannotSeeSearchHealth() throws Exception {
		mockMvc.perform(get("/api/admin/search/health"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotSeeSearchHealth() throws Exception {
		mockMvc.perform(get("/api/admin/search/health"))
				.andExpect(status().isForbidden());
	}

	@Test
	void anonymous_cannotEditSynonyms() throws Exception {
		mockMvc.perform(post("/api/admin/search/synonyms")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"term\":\"x\",\"synonyms\":[\"y\"]}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotReadOrEditSynonyms() throws Exception {
		mockMvc.perform(get("/api/admin/search/synonyms"))
				.andExpect(status().isForbidden());
		mockMvc.perform(post("/api/admin/search/synonyms")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"term\":\"x\",\"synonyms\":[\"y\"]}"))
				.andExpect(status().isForbidden());
	}

	@Test
	@WithMockAppUser(id = 1, admin = true)
	void admin_addsAndRemovesASynonym() throws Exception {
		mockMvc.perform(post("/api/admin/search/synonyms")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"term\":\"Jhola\",\"synonyms\":[\"tote bag\"],\"twoWay\":false}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0].term").value("jhola"))
				.andExpect(jsonPath("$.data[0].synonym").value("tote bag"));
		mockMvc.perform(delete("/api/admin/search/synonyms").param("term", "jhola").param("synonym", "tote bag"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data").value(1));
	}

	@Test
	@WithMockAppUser(id = 1, admin = true)
	void admin_cannotAddAnEmptySynonymList() throws Exception {
		mockMvc.perform(post("/api/admin/search/synonyms")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"term\":\"jhola\",\"synonyms\":[]}"))
				.andExpect(status().isBadRequest());
	}
}

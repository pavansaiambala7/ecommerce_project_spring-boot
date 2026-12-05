package com.shopkart.product.api;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.shopkart.support.PostgresTestBase;
import com.shopkart.support.TestTokens;

/**
 * Product's side of the contract with Order: the shapes Order's client reads,
 * and who may call. Order's side is order-service's RestProductCatalogTest.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestTokens.class)
@ActiveProfiles("test")
class InternalProductApiTest extends PostgresTestBase {

	/** Minted per request: a token taken once at class load can expire before the last test runs. */
	private static String service() {
		return "Bearer " + TestTokens.serviceToken("order");
	}
	private static final int RESERVATION = 710_001;

	private final MockMvc mockMvc;
	private final JdbcTemplate jdbc;
	private int originalQuantity;

	InternalProductApiTest(MockMvc mockMvc, JdbcTemplate jdbc) {
		this.mockMvc = mockMvc;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void remember() {
		originalQuantity = stock();
	}

	@AfterEach
	void restore() {
		jdbc.update("DELETE FROM stock_reservation WHERE reservation_id = ?", RESERVATION);
		jdbc.update("UPDATE product SET quantity = ? WHERE product_id = 3", originalQuantity);
	}

	private int stock() {
		return jdbc.queryForObject("SELECT quantity FROM product WHERE product_id = 3", Integer.class);
	}

	private static String reservation(int productId, int quantity) {
		return "{\"reservationId\":" + RESERVATION + ",\"lines\":[{\"productId\":" + productId + ",\"quantity\":"
				+ quantity + "}]}";
	}

	@Test
	void productsAreLookedUpByIdWithLivePriceAndStock() throws Exception {
		mockMvc.perform(get("/internal/products").param("ids", "3", "4", "999999")
				.header(HttpHeaders.AUTHORIZATION, service()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(2)))
				.andExpect(jsonPath("$.data[?(@.id == 3)].name").value("Fresh Red Apples (1kg)"))
				.andExpect(jsonPath("$.data[?(@.id == 3)].price").value(180.0))
				.andExpect(jsonPath("$.data[?(@.id == 3)].quantity").value(originalQuantity));
	}

	@Test
	void aReservationTakesStockReturnsTheSnapshotAndIsGivenBackOnRelease() throws Exception {
		mockMvc.perform(post("/internal/reservations").header(HttpHeaders.AUTHORIZATION, service())
				.contentType(MediaType.APPLICATION_JSON).content(reservation(3, 2)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0].productId").value(3))
				.andExpect(jsonPath("$.data[0].quantity").value(2))
				.andExpect(jsonPath("$.data[0].unitPrice").value(180.0))
				.andExpect(jsonPath("$.data[0].name").value("Fresh Red Apples (1kg)"));
		assertEquals(originalQuantity - 2, stock());

		// A retry answers with the first result and takes nothing more.
		mockMvc.perform(post("/internal/reservations").header(HttpHeaders.AUTHORIZATION, service())
				.contentType(MediaType.APPLICATION_JSON).content(reservation(3, 2)))
				.andExpect(status().isOk());
		assertEquals(originalQuantity - 2, stock());

		for (int i = 0; i < 2; i++) {
			mockMvc.perform(post("/internal/reservations/{id}/release", RESERVATION)
					.header(HttpHeaders.AUTHORIZATION, service()))
					.andExpect(status().isOk());
		}
		assertEquals(originalQuantity, stock(), "released once, however often asked");
	}

	@Test
	void shortStockIsA409AndAnUnknownProductA404() throws Exception {
		mockMvc.perform(post("/internal/reservations").header(HttpHeaders.AUTHORIZATION, service())
				.contentType(MediaType.APPLICATION_JSON).content(reservation(3, originalQuantity + 1)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.success").value(false));
		mockMvc.perform(post("/internal/reservations").header(HttpHeaders.AUTHORIZATION, service())
				.contentType(MediaType.APPLICATION_JSON).content(reservation(999_999, 1)))
				.andExpect(status().isNotFound());
		assertEquals(originalQuantity, stock());
	}

	@Test
	void onlyAServiceTokenOpensTheInternalApi() throws Exception {
		mockMvc.perform(get("/internal/products").param("ids", "3"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/internal/products").param("ids", "3")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.userToken(1, "admin", true)))
				.andExpect(status().isForbidden());
	}

	@Test
	void aServiceTokenNeverOpensTheShopperApi() throws Exception {
		mockMvc.perform(post("/api/chat").header(HttpHeaders.AUTHORIZATION, service())
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
				.andExpect(status().isForbidden());
	}
}

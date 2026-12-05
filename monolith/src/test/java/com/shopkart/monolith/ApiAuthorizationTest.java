package com.shopkart.monolith;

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
 * behaviour under test lives in the filters. The user, address and sign-in
 * paths moved to User with their controllers, and their rows of this matrix to
 * User's UserServiceIntegrationTest; the catalogue rows went to Product's
 * ApiAuthorizationTest.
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
	void anonymous_cannotCreateOrders() throws Exception {
		mockMvc.perform(post("/api/orders")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"items\":[{\"productId\":1,\"quantity\":1}]}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotRefundPayments() throws Exception {
		mockMvc.perform(post("/api/payments/refund/1"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotReadTheCart() throws Exception {
		mockMvc.perform(get("/api/cart"))
				.andExpect(status().isUnauthorized());
	}

	/**
	 * The storefront keeps sending whatever token it holds. On a public path an
	 * expired or broken one is ignored, as the monolith's filter ignored it,
	 * rather than turning browsing into a 401.
	 */
	@Test
	void anInvalidTokenIsIgnoredOnPublicPaths() throws Exception {
		mockMvc.perform(get("/api/payments/razorpay/config").header("Authorization", "Bearer not-a-token"))
				.andExpect(status().isOk());
	}

	@Test
	void anInvalidTokenIsRefusedElsewhere() throws Exception {
		mockMvc.perform(get("/api/cart").header("Authorization", "Bearer not-a-token"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.success").value(false));
	}

	// ---------------------------------------------------------------------
	// Ordinary authenticated users
	// ---------------------------------------------------------------------

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotCheckOutToAnotherCustomersAddress() throws Exception {
		mockMvc.perform(post("/api/cart/checkout")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"addressId\":999999}"))
				.andExpect(status().isNotFound());
	}

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotRefundPayments() throws Exception {
		mockMvc.perform(post("/api/payments/refund/1"))
				.andExpect(status().isForbidden());
	}

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotListAnotherUsersOrders() throws Exception {
		mockMvc.perform(get("/api/orders/user/1"))
				.andExpect(status().isForbidden());
	}
}

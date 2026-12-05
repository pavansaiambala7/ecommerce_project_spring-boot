package com.shopkart.payment;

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
 * behaviour under test lives in the filters. These are the payment rows of the
 * monolith's matrix, which moved here with Payment.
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
	void anonymous_cannotRefundPayments() throws Exception {
		mockMvc.perform(post("/api/payments/refund/1"))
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
	void anonymous_mayReadWhetherOnlinePaymentIsAvailable() throws Exception {
		mockMvc.perform(get("/api/payments/razorpay/config"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));
	}

	@Test
	void anonymous_cannotStartAPayment() throws Exception {
		mockMvc.perform(post("/api/payments/razorpay/orders/1"))
				.andExpect(status().isUnauthorized());
	}

	// ---------------------------------------------------------------------
	// Ordinary authenticated users
	// ---------------------------------------------------------------------

	@Test
	@WithMockAppUser(id = 2)
	void user_cannotRefundPayments() throws Exception {
		mockMvc.perform(post("/api/payments/refund/1"))
				.andExpect(status().isForbidden());
	}
}

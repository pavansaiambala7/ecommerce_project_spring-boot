package com.shopkart.product.client;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shopkart.support.PostgresTestBase;
import com.shopkart.support.TestTokens;

/**
 * "Where is my order?" through the real filter chain: the assistant must reach
 * Order carrying the shopper's own token.
 *
 * <p>Regression: the token was kept as the authentication's credentials, and
 * Spring Security erases the credentials of a username-password token once
 * authentication succeeds, so by the time the assistant asked there was nothing
 * to pass on. RestOrderLookupTest could not see it: it sets the security
 * context by hand, after the point where the erasure happens.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestTokens.class)
@ActiveProfiles("test")
class AssistantOrderLookupIntegrationTest extends PostgresTestBase {

	private static final WireMockServer ORDER = new WireMockServer(WireMockConfiguration.options().dynamicPort());

	static {
		ORDER.start();
	}

	@DynamicPropertySource
	static void orderService(DynamicPropertyRegistry registry) {
		registry.add("shopkart.services.order-uri", ORDER::baseUrl);
	}

	@AfterAll
	static void stop() {
		ORDER.stop();
	}

	private final MockMvc mockMvc;

	AssistantOrderLookupIntegrationTest(MockMvc mockMvc) {
		this.mockMvc = mockMvc;
	}

	@Test
	void theAssistantAsksOrderWithTheShoppersOwnToken() throws Exception {
		ORDER.stubFor(get("/internal/orders/41").willReturn(okJson("""
				{"success":true,"data":{"id":41,"customerId":2,"status":"PAID","totalAmount":360.00,"itemCount":2}}""")));
		String token = TestTokens.userToken(2, "lisa", false);

		mockMvc.perform(post("/api/chat").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"Where is my order #41?\",\"sessionId\":\"t\"}"))
				.andExpect(status().isOk());

		ORDER.verify(getRequestedFor(urlPathEqualTo("/internal/orders/41"))
				.withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + token)));
	}
}

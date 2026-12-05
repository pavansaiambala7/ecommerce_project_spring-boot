package com.shopkart.order.api;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.shopkart.common.security.CurrentUser;
import com.shopkart.common.security.ServicePrincipal;
import com.shopkart.common.security.TokenAuthentication;
import com.shopkart.order.support.StubCatalogue;
import com.shopkart.order.support.StubUserDirectory;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.OrderItem;
import com.shopkart.order.service.OrderService;
import com.shopkart.support.PostgresTestBase;

/**
 * Order's side of the contract with Product's assistant: GET /internal/orders/{id}
 * answers a service with any order, and a shopper with only their own.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InternalOrderApiTest extends PostgresTestBase {

	private final MockMvc mockMvc;
	private final OrderService orderService;
	private final StubCatalogue catalogue;
	private Order lisasOrder;

	InternalOrderApiTest(MockMvc mockMvc, OrderService orderService, StubCatalogue catalogue) {
		this.mockMvc = mockMvc;
		this.orderService = orderService;
		this.catalogue = catalogue;
	}

	@BeforeEach
	void placeAnOrder() {
		catalogue.reset();
		lisasOrder = orderService.createOrder(StubUserDirectory.LISA,
				List.of(new OrderItem(StubCatalogue.APPLES, 2)), null);
	}

	private static Jwt token(String subject) {
		return Jwt.withTokenValue("t").header("alg", "RS256").subject(subject)
				.issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
	}

	private static RequestPostProcessor shopper(int id) {
		return authentication(TokenAuthentication.authenticated(new CurrentUser(id, "u" + id, Set.of("ROLE_USER")),
				token(String.valueOf(id)), List.of(new SimpleGrantedAuthority("ROLE_USER"))));
	}

	private static RequestPostProcessor service() {
		return authentication(TokenAuthentication.authenticated(new ServicePrincipal("product"), token("product"),
				List.of(new SimpleGrantedAuthority(TokenAuthentication.AUTHORITY_INTERNAL))));
	}

	@Test
	void theOwnerSeesTheirOrdersHeadline() throws Exception {
		mockMvc.perform(get("/internal/orders/{id}", lisasOrder.getId()).with(shopper(StubUserDirectory.LISA)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.customerId").value(StubUserDirectory.LISA))
				.andExpect(jsonPath("$.data.status").value("CREATED"))
				.andExpect(jsonPath("$.data.itemCount").value(1));
	}

	@Test
	void someoneElsesOrderIsNotFoundRatherThanForbidden() throws Exception {
		mockMvc.perform(get("/internal/orders/{id}", lisasOrder.getId()).with(shopper(StubUserDirectory.ADMIN)))
				.andExpect(status().isNotFound());
	}

	@Test
	void aServiceSeesAnyOrder() throws Exception {
		mockMvc.perform(get("/internal/orders/{id}", lisasOrder.getId()).with(service()))
				.andExpect(status().isOk());
	}

	@Test
	void noOneElseGetsIn() throws Exception {
		mockMvc.perform(get("/internal/orders/{id}", lisasOrder.getId()))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void aPaymentMovesTheOrderToPaidAndARepeatIsHarmless() throws Exception {
		for (int i = 0; i < 2; i++) {
			mockMvc.perform(post("/internal/orders/{id}/payment-succeeded", lisasOrder.getId()).with(service())
					.contentType(MediaType.APPLICATION_JSON).content("{\"paymentId\":77}"))
					.andExpect(status().isOk());
		}
		mockMvc.perform(get("/internal/orders/{id}", lisasOrder.getId()).with(service()))
				.andExpect(jsonPath("$.data.status").value("PAID"));
	}

	/** Cancelled while the shopper was paying: an answer, which the relay reports back to Payment. */
	@Test
	void aPaymentForACancelledOrderIsRefused() throws Exception {
		orderService.cancelOrder(lisasOrder.getId(), StubUserDirectory.LISA, false);
		int stockAfterCancel = catalogue.stock(StubCatalogue.APPLES);

		mockMvc.perform(post("/internal/orders/{id}/payment-succeeded", lisasOrder.getId()).with(service())
				.contentType(MediaType.APPLICATION_JSON).content("{\"paymentId\":78}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.success").value(false));

		// Bug 1: the order stays cancelled and its stock is not taken again;
		// Payment refunds the money (RefusedPaymentRefundTest).
		mockMvc.perform(get("/internal/orders/{id}", lisasOrder.getId()).with(service()))
				.andExpect(jsonPath("$.data.status").value("CANCELLED"));
		org.junit.jupiter.api.Assertions.assertEquals(stockAfterCancel, catalogue.stock(StubCatalogue.APPLES));
	}

	@Test
	void aShopperCannotReportTheirOwnPayment() throws Exception {
		mockMvc.perform(post("/internal/orders/{id}/payment-succeeded", lisasOrder.getId())
				.with(shopper(StubUserDirectory.LISA))
				.contentType(MediaType.APPLICATION_JSON).content("{\"paymentId\":79}"))
				.andExpect(status().isForbidden());
	}
}

package com.shopkart.product.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.security.CurrentUser;
import com.shopkart.common.security.TokenAuthentication;
import com.shopkart.product.client.OrderLookup.OrderView;

/**
 * The assistant's side of the contract with Order: it asks as the shopper,
 * passing the shopper's own token on, and anything Order will not show - or
 * cannot, being down - is simply no order.
 */
class RestOrderLookupTest {

	private WireMockServer order;
	private RestOrderLookup lookup;

	@BeforeEach
	void start() {
		order = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		order.start();
		lookup = new RestOrderLookup(RestClient.builder(), new RemoteCalls(new ObjectMapper(), Duration.ofMillis(1)),
				order.baseUrl());
		Jwt token = Jwt.withTokenValue("shopper-token").header("alg", "RS256").subject("2")
				.issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
		SecurityContextHolder.getContext().setAuthentication(TokenAuthentication.authenticated(
				new CurrentUser(2, "lisa", java.util.Set.of("ROLE_USER")), token,
				List.of(new SimpleGrantedAuthority("ROLE_USER"))));
	}

	@AfterEach
	void stop() {
		order.stop();
		SecurityContextHolder.clearContext();
	}

	@Test
	void asksAsTheShopperAndReadsTheOrder() {
		order.stubFor(get("/internal/orders/41").willReturn(okJson("""
				{"success":true,"data":{"id":41,"customerId":2,"status":"PAID","totalAmount":360.00,"itemCount":2}}""")));

		OrderView view = lookup.findOrder(41).orElseThrow();
		assertThat(view.customerId()).isEqualTo(2);
		assertThat(view.status()).isEqualTo("PAID");
		assertThat(view.totalAmount()).isEqualByComparingTo(new BigDecimal("360"));
		assertThat(view.itemCount()).isEqualTo(2);
		order.verify(getRequestedFor(urlPathEqualTo("/internal/orders/41"))
				.withHeader("Authorization", equalTo("Bearer shopper-token")));
	}

	@Test
	void anOrderOrderWillNotShowIsNoOrder() {
		order.stubFor(get("/internal/orders/42").willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json").withBody("{\"success\":false,\"message\":\"nope\"}")));

		assertThat(lookup.findOrder(42)).isEmpty();
	}

	@Test
	void orderBeingDownIsNoOrderRatherThanAFailedChat() {
		order.stubFor(get("/internal/orders/43").willReturn(aResponse().withStatus(503)));

		assertThat(lookup.findOrder(43)).isEmpty();
	}
}

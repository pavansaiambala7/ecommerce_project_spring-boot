package com.shopkart.order.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceRestClients;
import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.order.client.ProductCatalog.ProductSummary;
import com.shopkart.order.client.StockReservations.Line;
import com.shopkart.order.client.StockReservations.ReservedLine;

/**
 * Order's side of the contract with Product: the requests it sends and how it
 * reads the answers, against a stubbed Product. Product's side is
 * InternalProductApiTest in product-service.
 */
class RestProductCatalogTest {

	private WireMockServer product;
	private RestProductCatalog catalog;

	@BeforeEach
	void start() {
		product = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		product.start();
		catalog = new RestProductCatalog(new ServiceRestClients(RestClient.builder(), () -> "service-token"),
				new RemoteCalls(new ObjectMapper(), Duration.ofMillis(1)), product.baseUrl());
	}

	@AfterEach
	void stop() {
		product.stop();
	}

	@Test
	void readsLiveProducts() {
		product.stubFor(get(urlPathEqualTo("/internal/products")).willReturn(okJson("""
				{"success":true,"data":[{"id":3,"name":"Fresh Red Apples (1kg)","price":180.00,"mrp":null,
				 "imageUrl":"apples.webp","quantity":148}]}""")));

		List<ProductSummary> products = catalog.findProducts(List.of(3, 99));

		assertThat(products).hasSize(1);
		assertThat(products.get(0).price()).isEqualByComparingTo("180");
		assertThat(products.get(0).quantity()).isEqualTo(148);
	}

	@Test
	void reservesAsThisServiceWithTheOrderIdAsKey() {
		product.stubFor(post("/internal/reservations").willReturn(okJson("""
				{"success":true,"data":[{"productId":3,"quantity":2,"unitPrice":180.00,
				 "name":"Fresh Red Apples (1kg)","imageUrl":"apples.webp"}]}""")));

		List<ReservedLine> reserved = catalog.reserve(41, List.of(new Line(3, 2)));

		assertThat(reserved).singleElement().satisfies(line -> {
			assertThat(line.unitPrice()).isEqualByComparingTo(new BigDecimal("180"));
			assertThat(line.name()).isEqualTo("Fresh Red Apples (1kg)");
		});
		product.verify(postRequestedFor(urlPathEqualTo("/internal/reservations"))
				.withHeader("Authorization", equalTo("Bearer service-token"))
				.withRequestBody(equalToJson("{\"reservationId\":41,\"lines\":[{\"productId\":3,\"quantity\":2}]}")));
	}

	@Test
	void shortStockIsTheSameRefusalAsBeforeAndIsNotRetried() {
		product.stubFor(post("/internal/reservations").willReturn(aResponse().withStatus(409)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"success\":false,\"message\":\"Only 1 left of Fresh Red Apples (1kg).\"}")));

		assertThatThrownBy(() -> catalog.reserve(42, List.of(new Line(3, 5))))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage("Only 1 left of Fresh Red Apples (1kg).");
		product.verify(1, postRequestedFor(urlPathEqualTo("/internal/reservations")));
	}

	@Test
	void anUnknownProductIsNotFound() {
		product.stubFor(post("/internal/reservations").willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"success\":false,\"message\":\"Product not found with id: 999\"}")));

		assertThatThrownBy(() -> catalog.reserve(43, List.of(new Line(999, 1))))
				.isInstanceOf(ResourceNotFoundException.class);
	}

	/** Release is keyed by the order id, so a lost answer is simply asked again. */
	@Test
	void aReleaseThatMeetsAnOutageIsRetried() {
		product.stubFor(post("/internal/reservations/44/release").inScenario("flaky")
				.whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
				.willReturn(aResponse().withStatus(502)).willSetStateTo("recovered"));
		product.stubFor(post("/internal/reservations/44/release").inScenario("flaky")
				.whenScenarioStateIs("recovered")
				.willReturn(okJson("{\"success\":true,\"message\":\"Reservation released\"}")));

		catalog.release(44);

		product.verify(2, postRequestedFor(urlPathEqualTo("/internal/reservations/44/release")));
	}
}

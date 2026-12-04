package com.shopkart.order.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.havingExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceClientProperties;
import com.shopkart.common.client.ServiceRestClients;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.exception.ServiceUnavailableException;
import com.shopkart.order.client.UserDirectory.DeliveryAddress;
import com.shopkart.order.client.UserDirectory.UserSummary;

/**
 * Order's side of the contract with User: the requests it sends and how it
 * reads the answers, against a stubbed User. User's side - that it really
 * answers these shapes - is UserServiceIntegrationTest in user-service.
 */
class RestUserDirectoryTest {

	private WireMockServer user;
	private RestUserDirectory directory;

	@BeforeEach
	void start() {
		user = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		user.start();
		ServiceClientProperties properties = new ServiceClientProperties();
		properties.setUserServiceUri(user.baseUrl());
		ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
		RestClient.Builder builder = RestClient.builder().messageConverters(converters -> converters
				.replaceAll(converter -> converter instanceof org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
						? new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(json)
						: converter));
		directory = new RestUserDirectory(new ServiceRestClients(builder, () -> "service-token"), properties,
				new RemoteCalls(json, Duration.ofMillis(1)));
	}

	@AfterEach
	void stop() {
		user.stop();
		MDC.clear();
	}

	@Test
	void looksUpUsersAsThisServiceAndPassesTheRequestIdOn() {
		user.stubFor(get(urlPathEqualTo("/internal/users")).willReturn(okJson("""
				{"success":true,"message":"Success","data":[
				  {"id":2,"username":"lisa","email":"lisa@gmail.com"}],
				 "timestamp":"2026-12-04T10:00:00"}""")));
		MDC.put("requestId", "req-123");

		List<UserSummary> users = directory.findUsers(List.of(2, 99));

		assertThat(users).containsExactly(new UserSummary(2, "lisa", "lisa@gmail.com"));
		user.verify(getRequestedFor(urlPathEqualTo("/internal/users"))
				.withQueryParam("ids", havingExactly("2", "99"))
				.withHeader("Authorization", equalTo("Bearer service-token"))
				.withHeader("X-Request-Id", equalTo("req-123")));
	}

	@Test
	void asksNothingForNoIds() {
		assertThat(directory.findUsers(List.of())).isEmpty();
		assertThat(user.getAllServeEvents()).isEmpty();
	}

	@Test
	void readsAnAddress() {
		user.stubFor(get("/internal/users/2/addresses/7").willReturn(okJson("""
				{"success":true,"data":{"id":7,"customerId":2,"fullName":"Asha Rao","phone":"9876543210",
				 "line1":"8, Church Street","line2":null,"landmark":null,"city":"Bengaluru",
				 "state":"Karnataka","pincode":"560001"}}""")));

		assertThat(directory.requireAddress(2, 7)).isEqualTo(new DeliveryAddress("Asha Rao", "9876543210",
				"8, Church Street", null, null, "Bengaluru", "Karnataka", "560001"));
	}

	@Test
	void anotherCustomersAddressIsStillNotFoundAndNotRetried() {
		user.stubFor(get("/internal/users/2/addresses/8").willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"success\":false,\"message\":\"Address not found\"}")));

		assertThatThrownBy(() -> directory.requireAddress(2, 8))
				.isInstanceOf(ResourceNotFoundException.class)
				.hasMessage("Address not found");
		user.verify(1, getRequestedFor(urlPathEqualTo("/internal/users/2/addresses/8")));
	}

	@Test
	void aFailingUserIsRetriedThenReportedUnavailable() {
		user.stubFor(get("/internal/users/2/addresses/9").willReturn(aResponse().withStatus(503)));

		assertThatThrownBy(() -> directory.requireAddress(2, 9)).isInstanceOf(ServiceUnavailableException.class);
		user.verify(4, getRequestedFor(urlPathEqualTo("/internal/users/2/addresses/9")));
	}
}

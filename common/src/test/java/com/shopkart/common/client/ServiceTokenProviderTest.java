package com.shopkart.common.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ServiceTokenProviderTest {

	private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-04T10:00:00Z"));
	private final Clock clock = new Clock() {
		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	};

	@Test
	void theTokenIsReusedUntilThirtySecondsBeforeItExpires() {
		RestClient.Builder builder = RestClient.builder().baseUrl("http://user");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(times(1), requestTo("http://user/internal/auth/service-token"))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().json("{\"clientId\":\"order\",\"clientSecret\":\"s3cret\"}"))
				.andRespond(withSuccess("{\"success\":true,\"data\":{\"accessToken\":\"first\",\"expiresIn\":300}}",
						MediaType.APPLICATION_JSON));
		server.expect(times(1), requestTo("http://user/internal/auth/service-token"))
				.andRespond(withSuccess("{\"success\":true,\"data\":{\"accessToken\":\"second\",\"expiresIn\":300}}",
						MediaType.APPLICATION_JSON));

		ServiceTokenProvider tokens = new ServiceTokenProvider(builder.build(), "order", "s3cret", clock);

		assertThat(tokens.token()).isEqualTo("first");
		now.set(now.get().plusSeconds(269));
		assertThat(tokens.token()).isEqualTo("first");
		now.set(now.get().plusSeconds(1));
		assertThat(tokens.token()).isEqualTo("second");
		server.verify();
	}
}

package com.shopkart.payment.outbox;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shopkart.common.client.ServiceTokenProvider;
import com.shopkart.common.outbox.Outbox;
import com.shopkart.common.outbox.OutboxOutcomeListener;
import com.shopkart.common.outbox.OutboxRelay;
import com.shopkart.support.PostgresTestBase;

/**
 * The outbox against a real database and a stubbed Order: a message exists only
 * if its transaction committed, is delivered as this service, survives Order
 * being down, and is never retried once Order has answered.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(OutboxRelayIntegrationTest.Wiring.class)
class OutboxRelayIntegrationTest extends PostgresTestBase {

	private static final WireMockServer ORDER = new WireMockServer(WireMockConfiguration.options().dynamicPort());

	static {
		ORDER.start();
	}

	@DynamicPropertySource
	static void order(DynamicPropertyRegistry registry) {
		registry.add("shopkart.outbox.destinations.order", ORDER::baseUrl);
	}

	@AfterAll
	static void stop() {
		ORDER.stop();
	}

	/** User is not running: the relay gets its token from here. */
	@TestConfiguration
	static class Wiring {

		static final List<String> REFUSALS = new ArrayList<>();

		@Bean
		@Primary
		ServiceTokenProvider testServiceTokens() {
			return new ServiceTokenProvider(null, "payment", "unused-secret-0123456789") {
				@Override
				public String token() {
					return "payment-token";
				}
			};
		}

		@Bean
		OutboxOutcomeListener recordingListener() {
			return (destination, path, body, reason) -> REFUSALS.add(path + " " + reason);
		}
	}

	private final Outbox outbox;
	private final OutboxRelay relay;
	private final TransactionTemplate transactions;
	private final JdbcTemplate jdbc;

	OutboxRelayIntegrationTest(Outbox outbox, OutboxRelay relay, TransactionTemplate transactions,
			JdbcTemplate jdbc) {
		this.outbox = outbox;
		this.relay = relay;
		this.transactions = transactions;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void reset() {
		ORDER.resetAll();
		jdbc.update("DELETE FROM outbox");
		Wiring.REFUSALS.clear();
	}

	private void send(String path, Object body) {
		transactions.executeWithoutResult(status -> outbox.send("order", path, body));
	}

	private String status(String path) {
		return jdbc.queryForObject("SELECT status FROM outbox WHERE path = ?", String.class, path);
	}

	@Test
	void aMessageIsWrittenOnlyInsideATransaction() {
		assertThrows(IllegalTransactionStateException.class,
				() -> outbox.send("order", "/internal/orders/1/payment-succeeded", Map.of("paymentId", 1)));
	}

	@Test
	void aMessageWhoseTransactionRolledBackIsNeverSent() {
		transactions.executeWithoutResult(status -> {
			outbox.send("order", "/internal/orders/2/payment-succeeded", Map.of("paymentId", 2));
			status.setRollbackOnly();
		});

		assertEquals(0, relay.deliverBatch());
		assertEquals(0, ORDER.getAllServeEvents().size());
	}

	@Test
	void aMessageIsDeliveredAsThisServiceAndMarkedDelivered() {
		ORDER.stubFor(post("/internal/orders/3/payment-succeeded").willReturn(okJson("{\"success\":true}")));
		send("/internal/orders/3/payment-succeeded", Map.of("paymentId", 7));

		relay.deliverBatch();

		ORDER.verify(postRequestedFor(urlPathEqualTo("/internal/orders/3/payment-succeeded"))
				.withHeader("Authorization", equalTo("Bearer payment-token"))
				.withRequestBody(equalToJson("{\"paymentId\":7}")));
		assertEquals("DELIVERED", status("/internal/orders/3/payment-succeeded"));
		assertEquals(0, relay.deliverBatch(), "and not sent again");
	}

	@Test
	void orderBeingDownDelaysTheMessageWithoutLosingIt() {
		ORDER.stubFor(post("/internal/orders/4/payment-succeeded").willReturn(aResponse().withStatus(503)));
		send("/internal/orders/4/payment-succeeded", Map.of("paymentId", 8));

		relay.deliverBatch();

		assertEquals("PENDING", status("/internal/orders/4/payment-succeeded"));
		assertTrue(jdbc.queryForObject("SELECT next_attempt_at > CURRENT_TIMESTAMP FROM outbox WHERE path = ?",
				Boolean.class, "/internal/orders/4/payment-succeeded"), "backed off before the next attempt");

		// Due again, and Order is back.
		jdbc.update("UPDATE outbox SET next_attempt_at = CURRENT_TIMESTAMP");
		ORDER.stubFor(post("/internal/orders/4/payment-succeeded").willReturn(okJson("{\"success\":true}")));
		relay.deliverBatch();

		assertEquals("DELIVERED", status("/internal/orders/4/payment-succeeded"));
		assertEquals(2, jdbc.queryForObject("SELECT attempts FROM outbox WHERE path = ?", Integer.class,
				"/internal/orders/4/payment-succeeded"));
	}

	@Test
	void aRefusalIsAnAnswerReportedOnceAndNeverRetried() {
		ORDER.stubFor(post("/internal/orders/5/payment-succeeded").willReturn(aResponse().withStatus(409)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"success\":false,\"message\":\"Order 5 can no longer be paid.\"}")));
		send("/internal/orders/5/payment-succeeded", Map.of("paymentId", 9));

		relay.deliverBatch();
		jdbc.update("UPDATE outbox SET next_attempt_at = CURRENT_TIMESTAMP");
		relay.deliverBatch();

		assertEquals("REFUSED", status("/internal/orders/5/payment-succeeded"));
		assertEquals(List.of("/internal/orders/5/payment-succeeded Order 5 can no longer be paid."), Wiring.REFUSALS);
		ORDER.verify(1, postRequestedFor(urlPathEqualTo("/internal/orders/5/payment-succeeded")));
	}

	@Test
	void aMalformedMessageIsParkedForAPerson() {
		ORDER.stubFor(post("/internal/orders/6/payment-refunded").willReturn(aResponse().withStatus(400)));
		send("/internal/orders/6/payment-refunded", Map.of("paymentId", 10));

		relay.deliverBatch();

		assertEquals("DEAD", status("/internal/orders/6/payment-refunded"));
	}
}

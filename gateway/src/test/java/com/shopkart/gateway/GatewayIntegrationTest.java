package com.shopkart.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * The gateway between a real Redis and stubbed services: token checks, the
 * rate-limit tiers and their 429, request ids, and the errors it answers itself.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayIntegrationTest {

	private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
			.withExposedPorts(6379);
	private static final WireMockServer SERVICES = new WireMockServer(WireMockConfiguration.options().dynamicPort());
	private static final RSAKey KEY;

	static {
		REDIS.start();
		SERVICES.start();
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			KeyPair pair = generator.generateKeyPair();
			KEY = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate())
					.keyID("test-key").build();
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", REDIS::getHost);
		registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
		registry.add("services.user.uri", SERVICES::baseUrl);
		registry.add("services.product.uri", SERVICES::baseUrl);
		registry.add("services.order.uri", SERVICES::baseUrl);
		// Nothing listens here: Payment is "down".
		registry.add("services.payment.uri", () -> "http://localhost:1");
		registry.add("app.jwt.jwk-set-uri", () -> SERVICES.baseUrl() + "/.well-known/jwks.json");
		registry.add("app.ratelimit.trust-forwarded-for", () -> "true");
	}

	@AfterAll
	static void stop() {
		SERVICES.stop();
	}

	private final WebTestClient client;

	GatewayIntegrationTest(WebTestClient client) {
		this.client = client;
	}

	@BeforeEach
	void stubServices() {
		SERVICES.resetAll();
		SERVICES.stubFor(get("/.well-known/jwks.json")
				.willReturn(okJson(new JWKSet(KEY.toPublicJWK()).toString())));
		SERVICES.stubFor(any(anyUrl()).atPriority(10).willReturn(okJson("{\"success\":true}")));
	}

	/** Each test its own client address, so their rate-limit buckets never meet. */
	private static String freshAddress() {
		return "10.0." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250);
	}

	private static String token(String subject, Instant expiry) throws Exception {
		SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(),
				new JWTClaimsSet.Builder().subject(subject).issuer("jtspringproject")
						.claim("username", "lisa").claim("role", "ROLE_NORMAL")
						.issueTime(new Date()).expirationTime(Date.from(expiry)).build());
		jwt.sign(new RSASSASigner(KEY));
		return jwt.serialize();
	}

	@Test
	void aPublicPathIsForwardedWithARequestId() {
		client.get().uri("/api/products").header("X-Forwarded-For", freshAddress()).exchange()
				.expectStatus().isOk()
				.expectHeader().exists("X-Request-Id");

		SERVICES.verify(getRequestedFor(urlEqualTo("/api/products"))
				.withHeader("X-Request-Id", matching("[0-9a-f]{8}")));
	}

	@Test
	void aSafeRequestIdFromTheCallerIsKeptAndAnUnsafeOneReplaced() {
		client.get().uri("/api/products").header("X-Request-Id", "trace-42")
				.header("X-Forwarded-For", freshAddress()).exchange()
				.expectHeader().valueEquals("X-Request-Id", "trace-42");
		client.get().uri("/api/categories").header("X-Request-Id", "spaces and ; are not an id")
				.header("X-Forwarded-For", freshAddress()).exchange()
				.expectHeader().value("X-Request-Id", id -> org.assertj.core.api.Assertions.assertThat(id)
						.matches("[0-9a-f]{8}"));
	}

	@Test
	void aProtectedPathWithoutATokenIsRefusedHereWithTheEnvelope() {
		client.get().uri("/api/cart").header("X-Forwarded-For", freshAddress()).exchange()
				.expectStatus().isUnauthorized()
				.expectBody()
				.jsonPath("$.success").isEqualTo(false)
				.jsonPath("$.message").isEqualTo("Authentication required. Supply a valid Bearer token.");

		SERVICES.verify(0, getRequestedFor(urlPathEqualTo("/api/cart")));
	}

	@Test
	void aValidTokenIsForwardedUntouched() throws Exception {
		String token = token("2", Instant.now().plusSeconds(600));

		client.get().uri("/api/cart").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
				.header("X-Forwarded-For", freshAddress()).exchange()
				.expectStatus().isOk();

		SERVICES.verify(getRequestedFor(urlPathEqualTo("/api/cart"))
				.withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + token)));
	}

	@Test
	void anExpiredTokenIsRefusedOnProtectedPathsButIgnoredOnPublicOnes() throws Exception {
		String expired = token("2", Instant.now().minusSeconds(60));

		client.get().uri("/api/orders").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
				.header("X-Forwarded-For", freshAddress()).exchange()
				.expectStatus().isUnauthorized();
		client.get().uri("/api/products").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
				.header("X-Forwarded-For", freshAddress()).exchange()
				.expectStatus().isOk();
	}

	@Test
	void theWebhookPassesWithoutAToken() {
		client.post().uri("/api/payments/razorpay/webhook").header("X-Forwarded-For", freshAddress())
				.contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
				// Payment is down in this test; what matters is that the gateway
				// tried to forward it rather than demanding a token.
				.expectStatus().isEqualTo(503);
	}

	@Test
	void theSixthSignInAttemptInAMinuteIsRefusedWithRetryAfter() {
		String address = freshAddress();
		for (int i = 0; i < 5; i++) {
			client.post().uri("/api/auth/login").header("X-Forwarded-For", address)
					.contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
					.expectStatus().isOk()
					.expectHeader().valueEquals("X-RateLimit-Limit", "5")
					.expectHeader().valueEquals("X-RateLimit-Remaining", String.valueOf(4 - i));
		}

		client.post().uri("/api/auth/login").header("X-Forwarded-For", address)
				.contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
				.expectStatus().isEqualTo(429)
				.expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "12")
				.expectHeader().doesNotExist("X-RateLimit-Requested-Tokens")
				.expectBody()
				.jsonPath("$.success").isEqualTo(false)
				.jsonPath("$.message").isEqualTo("Rate limit exceeded. Retry in 12 seconds.");

		// Another tier, another budget.
		client.get().uri("/api/products").header("X-Forwarded-For", address).exchange()
				.expectStatus().isOk();
	}

	@Test
	void aSignedInShopperIsCountedByAccountNotAddress() throws Exception {
		String token = token(UUID.randomUUID().toString(), Instant.now().plusSeconds(600));
		for (int i = 0; i < 10; i++) {
			client.post().uri("/api/chat").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
					.header("X-Forwarded-For", freshAddress())
					.contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
					.expectStatus().isOk();
		}
		client.post().uri("/api/chat").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
				.header("X-Forwarded-For", freshAddress())
				.contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
				.expectStatus().isEqualTo(429)
				.expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "6");
	}

	@Test
	void anUnreachableServiceIsA503WithTheEnvelope() throws Exception {
		client.get().uri("/api/payments/order/1")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + token("2", Instant.now().plusSeconds(600)))
				.header("X-Forwarded-For", freshAddress()).exchange()
				.expectStatus().isEqualTo(503)
				.expectBody()
				.jsonPath("$.success").isEqualTo(false)
				.jsonPath("$.message").isEqualTo("The service is temporarily unavailable. Please try again shortly.");
	}

	@Test
	void internalPathsAreNotRouted() {
		client.get().uri("/internal/users?ids=1").header("X-Forwarded-For", freshAddress()).exchange()
				.expectStatus().isNotFound()
				.expectBody().jsonPath("$.success").isEqualTo(false);

		SERVICES.verify(0, getRequestedFor(urlPathEqualTo("/internal/users")));
	}

	@Test
	void corsPreflightIsAnsweredForTheConfiguredOrigin() {
		client.options().uri("/api/cart")
				.header(HttpHeaders.ORIGIN, "http://localhost:3000")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Idempotency-Key")
				.exchange()
				.expectStatus().isOk()
				.expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000");
	}
}

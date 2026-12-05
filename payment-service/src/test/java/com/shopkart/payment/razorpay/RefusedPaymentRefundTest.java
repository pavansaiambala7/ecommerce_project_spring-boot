package com.shopkart.payment.razorpay;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shopkart.common.client.ServiceTokenProvider;
import com.shopkart.common.outbox.OutboxRelay;
import com.shopkart.payment.dao.PaymentDao;
import com.shopkart.payment.model.Payment;
import com.shopkart.support.PostgresTestBase;

/**
 * Bug 1: a payment captured for an order that was cancelled while the shopper
 * was paying kept the money. Order refuses the payment (409) and stays
 * CANCELLED - its side is InternalOrderApiTest - and Payment must now give the
 * money back rather than only log that it ought to.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(RefusedPaymentRefundTest.Wiring.class)
class RefusedPaymentRefundTest extends PostgresTestBase {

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

	@TestConfiguration
	static class Wiring {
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
	}

	@MockBean
	private RazorpayGateway gateway;

	private final RazorpayWebhookService webhooks;
	private final OutboxRelay relay;
	private final PaymentDao payments;
	private final JdbcTemplate jdbc;

	RefusedPaymentRefundTest(RazorpayWebhookService webhooks, OutboxRelay relay, PaymentDao payments,
			JdbcTemplate jdbc) {
		this.webhooks = webhooks;
		this.relay = relay;
		this.payments = payments;
		this.jdbc = jdbc;
	}

	private int paymentId;

	@BeforeEach
	void aPendingRazorpayPayment() {
		ORDER.resetAll();
		jdbc.update("DELETE FROM outbox");
		jdbc.update("DELETE FROM payments WHERE order_id = 501");
		Payment payment = new Payment();
		payment.setOrderId(501);
		payment.setCustomerId(2);
		payment.setAmount(new BigDecimal("360.00"));
		payment.setMethod(Payment.PaymentMethod.CARD);
		payment.setStatus(Payment.PaymentStatus.PENDING);
		payment.setTransactionId("rzp-order-501");
		payment.setRazorpayOrderId("order_501");
		paymentId = payments.save(payment).getId();
		when(gateway.isConfigured()).thenReturn(true);
	}

	private void captured() {
		webhooks.process("evt_501", "payment.captured", new JSONObject("""
				{"payload":{"payment":{"entity":{"id":"pay_501","order_id":"order_501"}}}}"""));
	}

	@Test
	void aPaymentForAnOrderCancelledMeanwhileIsRefunded() {
		ORDER.stubFor(post("/internal/orders/501/payment-succeeded").willReturn(aResponse().withStatus(409)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"success\":false,\"message\":\"Order 501 can no longer be paid.\"}")));

		captured();
		relay.deliverBatch();

		verify(gateway).refund("pay_501");
		Payment payment = payments.findById(paymentId).orElseThrow();
		assertEquals(Payment.PaymentStatus.REFUNDED, payment.getStatus());
		assertTrue(payment.getFailureReason().contains("no longer payable"), payment.getFailureReason());
		ORDER.verify(1, postRequestedFor(urlPathEqualTo("/internal/orders/501/payment-succeeded")));
	}

	@Test
	void aPaymentOrderAcceptsIsNotRefunded() {
		ORDER.stubFor(post("/internal/orders/501/payment-succeeded")
				.willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
						.withBody("{\"success\":true}")));

		captured();
		relay.deliverBatch();

		verify(gateway, never()).refund(org.mockito.ArgumentMatchers.anyString());
		assertEquals(Payment.PaymentStatus.SUCCESS, payments.findById(paymentId).orElseThrow().getStatus());
	}
}

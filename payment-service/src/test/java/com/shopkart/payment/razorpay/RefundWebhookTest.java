package com.shopkart.payment.razorpay;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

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
 * Bug 4: Razorpay's refund.processed webhook marked the payment REFUNDED and
 * stopped there - the order stayed PAID and its stock was never returned. It
 * must tell Order exactly as an admin refund does, once, however often Razorpay
 * delivers it. Order's side (REFUNDED, stock back, repeat harmless) is in
 * OrderServiceTest.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(RefundWebhookTest.Wiring.class)
class RefundWebhookTest extends PostgresTestBase {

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

	RefundWebhookTest(RazorpayWebhookService webhooks, OutboxRelay relay, PaymentDao payments,
			JdbcTemplate jdbc) {
		this.webhooks = webhooks;
		this.relay = relay;
		this.payments = payments;
		this.jdbc = jdbc;
	}

	private int paymentId;

	@BeforeEach
	void aCapturedRazorpayPayment() {
		ORDER.resetAll();
		jdbc.update("DELETE FROM outbox");
		jdbc.update("DELETE FROM payments WHERE order_id = 601");
		Payment payment = new Payment();
		payment.setOrderId(601);
		payment.setCustomerId(2);
		payment.setAmount(new BigDecimal("360.00"));
		payment.setMethod(Payment.PaymentMethod.CARD);
		payment.setStatus(Payment.PaymentStatus.SUCCESS);
		payment.setTransactionId("pay_601");
		payment.setRazorpayOrderId("order_601");
		payment.setRazorpayPaymentId("pay_601");
		paymentId = payments.save(payment).getId();
		ORDER.stubFor(post("/internal/orders/601/payment-refunded").willReturn(aResponse().withStatus(200)
				.withHeader("Content-Type", "application/json").withBody("{\"success\":true}")));
	}

	private void refundProcessed(String eventId) {
		webhooks.process(eventId, "refund.processed", new JSONObject("""
				{"payload":{"refund":{"entity":{"id":"rfnd_601","payment_id":"pay_601"}}}}"""));
	}

	@Test
	void aRefundMadeInRazorpayTellsOrder() {
		refundProcessed("evt_rf_1");
		relay.deliverBatch();

		assertEquals(Payment.PaymentStatus.REFUNDED, payments.findById(paymentId).orElseThrow().getStatus());
		ORDER.verify(1, postRequestedFor(urlPathEqualTo("/internal/orders/601/payment-refunded")));
	}

	@Test
	void aReplayedRefundWebhookChangesNothing() {
		refundProcessed("evt_rf_2");
		relay.deliverBatch();
		refundProcessed("evt_rf_2_again");
		relay.deliverBatch();

		ORDER.verify(1, postRequestedFor(urlPathEqualTo("/internal/orders/601/payment-refunded")));
		verify(gateway, never()).refund(org.mockito.ArgumentMatchers.anyString());
	}
}

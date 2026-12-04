package com.shopkart.common.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.exception.ServiceUnavailableException;

class RemoteCallsTest {

	private final RemoteCalls calls = new RemoteCalls(new ObjectMapper(), Duration.ofMillis(1));

	@Test
	void aServerErrorIsRetriedUntilItSucceeds() {
		AtomicInteger attempts = new AtomicInteger();
		String result = calls.retryable("product", () -> {
			if (attempts.incrementAndGet() < 3) {
				throw HttpServerErrorException.create(HttpStatus.BAD_GATEWAY, "Bad Gateway", HttpHeaders.EMPTY,
						new byte[0], StandardCharsets.UTF_8);
			}
			return "ok";
		});
		assertThat(result).isEqualTo("ok");
		assertThat(attempts).hasValue(3);
	}

	@Test
	void aTimeoutIsRetriedThreeTimesThenReportedAsUnavailable() {
		AtomicInteger attempts = new AtomicInteger();
		assertThatThrownBy(() -> calls.retryable("user", () -> {
			attempts.incrementAndGet();
			throw new ResourceAccessException("Read timed out");
		})).isInstanceOf(ServiceUnavailableException.class);
		assertThat(attempts).hasValue(4);
	}

	@Test
	void aRefusalIsNeverRetriedAndKeepsTheProvidersMessage() {
		AtomicInteger attempts = new AtomicInteger();
		assertThatThrownBy(() -> calls.retryable("product", () -> {
			attempts.incrementAndGet();
			throw clientError(HttpStatus.CONFLICT, "{\"success\":false,\"message\":\"Only 2 left of Mug\"}");
		})).isInstanceOf(BusinessRuleException.class).hasMessage("Only 2 left of Mug");
		assertThat(attempts).hasValue(1);
	}

	@Test
	void notFoundAndForbiddenMapBackToTheirInProcessExceptions() {
		assertThatThrownBy(() -> calls.retryable("user",
				() -> { throw clientError(HttpStatus.NOT_FOUND, "{\"message\":\"Address not found\"}"); }))
				.isInstanceOf(ResourceNotFoundException.class).hasMessage("Address not found");
		assertThatThrownBy(() -> calls.retryable("user",
				() -> { throw clientError(HttpStatus.FORBIDDEN, "{\"message\":\"nope\"}"); }))
				.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void aCallThatMustRunOnceIsNotRetried() {
		AtomicInteger attempts = new AtomicInteger();
		assertThatThrownBy(() -> calls.once("payment", () -> {
			attempts.incrementAndGet();
			throw new ResourceAccessException("Connection refused");
		})).isInstanceOf(ServiceUnavailableException.class);
		assertThat(attempts).hasValue(1);
	}

	@Test
	void refusalsDoNotOpenTheCircuit() {
		for (int i = 0; i < 30; i++) {
			assertThatThrownBy(() -> calls.once("order",
					() -> { throw clientError(HttpStatus.NOT_FOUND, "{}"); }))
					.isInstanceOf(ResourceNotFoundException.class);
		}
		assertThat(calls.once("order", () -> "still closed")).isEqualTo("still closed");
	}

	@Test
	void repeatedOutagesOpenTheCircuitAndStopCallingTheProvider() {
		AtomicInteger attempts = new AtomicInteger();
		for (int i = 0; i < 10; i++) {
			assertThatThrownBy(() -> calls.once("payment", () -> {
				attempts.incrementAndGet();
				throw new ResourceAccessException("down");
			})).isInstanceOf(ServiceUnavailableException.class);
		}
		int before = attempts.get();
		assertThatThrownBy(() -> calls.once("payment", () -> {
			attempts.incrementAndGet();
			return "never";
		})).isInstanceOf(ServiceUnavailableException.class);
		assertThat(attempts).hasValue(before);
	}

	private static HttpClientErrorException clientError(HttpStatus status, String body) {
		return HttpClientErrorException.create(status, status.getReasonPhrase(), HttpHeaders.EMPTY,
				body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
	}
}

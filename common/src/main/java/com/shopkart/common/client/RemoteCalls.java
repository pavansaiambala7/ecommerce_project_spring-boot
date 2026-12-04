package com.shopkart.common.client;

import java.time.Duration;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.common.exception.ServiceUnavailableException;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

/**
 * Every call one service makes to another goes through here.
 *
 * <p>Two kinds of failure are treated very differently. A 4xx is an answer: the
 * provider understood and said no - 404 not found, 409 refused - so it is never
 * retried, and it is turned back into the same exception the call raised while
 * it was in-process, so callers and the global exception handler behave exactly
 * as before the split. A 5xx or a timeout is not an answer, so reads and
 * idempotent writes are retried with backoff, and a circuit breaker per provider
 * stops a service that is down from being hammered while it recovers. When that
 * runs out the caller gets a 503: the request was fine, try again later.
 *
 * <p>Non-idempotent writes are not retried here. Every write in this system is
 * keyed - reservations by order id, payment events by payment id - so callers
 * mark them retryable; anything that is not must say so.
 */
public class RemoteCalls {

	private static final Logger log = LoggerFactory.getLogger(RemoteCalls.class);

	private final CircuitBreakerRegistry breakers;
	private final RetryRegistry retries;
	private final ObjectMapper objectMapper;

	public RemoteCalls(ObjectMapper objectMapper) {
		this(objectMapper, Duration.ofMillis(200));
	}

	/** @param firstBackoff the first retry's delay; it doubles on each attempt */
	public RemoteCalls(ObjectMapper objectMapper, Duration firstBackoff) {
		this.objectMapper = objectMapper;
		this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
				.slidingWindowSize(20)
				.minimumNumberOfCalls(10)
				.failureRateThreshold(50)
				.waitDurationInOpenState(Duration.ofSeconds(30))
				// Only outages count against the breaker. A provider answering 404
				// or 409 is healthy, and opening the circuit on it would turn
				// ordinary refusals into an outage.
				.recordException(RemoteCalls::isOutage)
				.build());
		this.retries = RetryRegistry.of(RetryConfig.custom()
				.maxAttempts(4)
				.intervalFunction(IntervalFunction.ofExponentialBackoff(firstBackoff, 2))
				.retryOnException(RemoteCalls::isOutage)
				.build());
	}

	/** A call that may safely run more than once: a read, or a keyed write. */
	public <T> T retryable(String provider, Supplier<T> call) {
		return execute(provider, Retry.decorateSupplier(retries.retry(provider),
				CircuitBreaker.decorateSupplier(breakers.circuitBreaker(provider), call)));
	}

	/** A call that must run at most once. */
	public <T> T once(String provider, Supplier<T> call) {
		return execute(provider, CircuitBreaker.decorateSupplier(breakers.circuitBreaker(provider), call));
	}

	public void retryable(String provider, Runnable call) {
		retryable(provider, () -> {
			call.run();
			return null;
		});
	}

	private <T> T execute(String provider, Supplier<T> decorated) {
		try {
			return decorated.get();
		} catch (RestClientResponseException e) {
			if (isOutage(e)) {
				throw unavailable(provider, e);
			}
			throw translate(e);
		} catch (ResourceAccessException e) {
			throw unavailable(provider, e);
		} catch (CallNotPermittedException e) {
			throw new ServiceUnavailableException("The " + provider + " service is unavailable. Try again shortly.", e);
		}
	}

	private static boolean isOutage(Throwable e) {
		return e instanceof HttpServerErrorException || e instanceof ResourceAccessException;
	}

	private static ServiceUnavailableException unavailable(String provider, Exception cause) {
		log.warn("Call to {} failed after retries: {}", provider, cause.getMessage());
		return new ServiceUnavailableException("The " + provider + " service is unavailable. Try again shortly.",
				cause);
	}

	/** Turns a provider's refusal back into the exception it would have been in-process. */
	RuntimeException translate(RestClientResponseException e) {
		String message = messageOf(e);
		HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
		if (status == HttpStatus.NOT_FOUND) {
			return new ResourceNotFoundException(message);
		}
		if (status == HttpStatus.CONFLICT || status == HttpStatus.BAD_REQUEST
				|| status == HttpStatus.UNPROCESSABLE_ENTITY) {
			return new BusinessRuleException(message);
		}
		if (status == HttpStatus.FORBIDDEN) {
			return new AccessDeniedException(message);
		}
		// 401 means this service's own credentials were refused: a deployment
		// fault, not something the caller can fix by retrying.
		return new ServiceUnavailableException("A dependent service refused this service's credentials.", e);
	}

	private String messageOf(RestClientResponseException e) {
		try {
			JsonNode body = objectMapper.readTree(e.getResponseBodyAsString());
			if (body != null && body.hasNonNull("message")) {
				return body.get("message").asText();
			}
		} catch (Exception ignored) {
			// Not the envelope; fall through to the status text.
		}
		return e.getStatusText();
	}
}

package com.shopkart.gateway.ratelimit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import com.shopkart.gateway.web.ApiErrors;

import reactor.core.publisher.Mono;

/**
 * Makes the gateway's rate limiting answer the way the API documents it.
 *
 * <p>Spring Cloud Gateway's limiter refuses with an empty 429 and reports its
 * bucket in tokens. The storefront reads {@code Retry-After} to tell the shopper
 * when to try again, and the API promises the error envelope on every refusal,
 * so the refusal is rewritten here: the envelope with the API's message,
 * {@code Retry-After}, and the limit and remaining count in requests rather than
 * tokens.
 *
 * <p>Requests are priced in tokens because the limiter only refills whole tokens
 * per second: "5 a minute" is a bucket of 60 refilling 1 a second, with each
 * request costing 12. A refused request therefore has to wait for one request's
 * worth of tokens, which is {@code requested / replenish} seconds.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RateLimitResponseFilter implements WebFilter {

	private static final Logger log = LoggerFactory.getLogger(RateLimitResponseFilter.class);

	static final String REMAINING = "X-RateLimit-Remaining";
	static final String BURST = "X-RateLimit-Burst-Capacity";
	static final String REPLENISH = "X-RateLimit-Replenish-Rate";
	static final String REQUESTED = "X-RateLimit-Requested-Tokens";
	static final String LIMIT = "X-RateLimit-Limit";

	private final ApiErrors errors;

	public RateLimitResponseFilter(ApiErrors errors) {
		this.errors = errors;
	}

	@Override
	public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
		ServerHttpResponse original = exchange.getResponse();
		ServerHttpResponseDecorator decorated = new ServerHttpResponseDecorator(original) {
			@Override
			public Mono<Void> setComplete() {
				if (getStatusCode() != null && getStatusCode().value() == HttpStatus.TOO_MANY_REQUESTS.value()) {
					long retryAfter = retryAfterSeconds(getHeaders());
					rewriteHeaders(getHeaders());
					getHeaders().set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
					log.warn("Rate limit exceeded: tier={} path={}", ClientKeyResolver.tierOf(exchange),
							exchange.getRequest().getPath().value());
					return errors.write(getDelegate(), HttpStatus.TOO_MANY_REQUESTS,
							"Rate limit exceeded. Retry in " + retryAfter + " seconds.");
				}
				return super.setComplete();
			}
		};
		decorated.beforeCommit(() -> {
			rewriteHeaders(decorated.getHeaders());
			return Mono.empty();
		});
		return chain.filter(exchange.mutate().response(decorated).build());
	}

	static long retryAfterSeconds(HttpHeaders headers) {
		long requested = number(headers.getFirst(REQUESTED), 1);
		long replenish = Math.max(1, number(headers.getFirst(REPLENISH), 1));
		return Math.max(1, (requested + replenish - 1) / replenish);
	}

	/** Tokens to requests, under the API's X-RateLimit header names. */
	static void rewriteHeaders(HttpHeaders headers) {
		if (!headers.containsKey(REQUESTED)) {
			return;
		}
		long requested = Math.max(1, number(headers.getFirst(REQUESTED), 1));
		long burst = number(headers.getFirst(BURST), 0);
		long remaining = Math.max(0, number(headers.getFirst(REMAINING), 0));
		headers.set(LIMIT, String.valueOf(burst / requested));
		headers.set(REMAINING, String.valueOf(remaining / requested));
		headers.remove(BURST);
		headers.remove(REPLENISH);
		headers.remove(REQUESTED);
	}

	private static long number(String value, long fallback) {
		try {
			return value == null ? fallback : Long.parseLong(value.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}

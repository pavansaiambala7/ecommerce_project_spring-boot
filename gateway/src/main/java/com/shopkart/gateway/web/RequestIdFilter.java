package com.shopkart.gateway.web;

import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

/**
 * Gives every request an id at the edge and sends it on to the service, which
 * logs it and passes it to every service it calls in turn. One id then selects a
 * shopper's request out of the logs of all four services.
 *
 * <p>Runs first, so that even a request the gateway refuses itself - 401, 429 -
 * carries an id the shopper can quote.
 *
 * <p>A caller-supplied id is kept only if it is short and plain. It ends up in
 * every service's log lines, and a header with newlines in it would let a caller
 * forge whole lines there.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter implements WebFilter {

	public static final String HEADER = "X-Request-Id";
	private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

	@Override
	public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
		String supplied = exchange.getRequest().getHeaders().getFirst(HEADER);
		String requestId = supplied != null && SAFE_ID.matcher(supplied).matches()
				? supplied
				: UUID.randomUUID().toString().substring(0, 8);

		ServerHttpRequest request = exchange.getRequest().mutate()
				.headers(headers -> headers.set(HEADER, requestId))
				.build();
		exchange.getResponse().getHeaders().set(HEADER, requestId);
		return chain.filter(exchange.mutate().request(request).build());
	}
}

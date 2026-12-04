package com.shopkart.gateway.ratelimit;

import java.net.InetSocketAddress;
import java.security.Principal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

/**
 * Whose bucket a request spends from: the tier it falls in, and the caller.
 *
 * <p>The tier comes from the route's {@code tier} metadata rather than the route
 * id. Several routes share a tier - the general API limit spans all four
 * services - and the monolith counted all of it in one bucket per caller, so
 * splitting the routes must not quietly multiply the limit by four.
 *
 * <p>The caller is the signed-in user when the token checked out, otherwise the
 * client address. A user keeps one budget across devices and networks, and
 * shoppers behind one office NAT no longer share a budget once signed in.
 *
 * <p>X-Forwarded-For is only consulted when explicitly trusted. Behind a proxy
 * that does not overwrite it, an attacker controls the header and can present a
 * fresh identity on every request. nginx overwrites it, so compose trusts it.
 */
@Component("clientKeyResolver")
public class ClientKeyResolver implements KeyResolver {

	private final boolean trustForwardedFor;

	public ClientKeyResolver(@Value("${app.ratelimit.trust-forwarded-for:false}") boolean trustForwardedFor) {
		this.trustForwardedFor = trustForwardedFor;
	}

	@Override
	public Mono<String> resolve(ServerWebExchange exchange) {
		String tier = tierOf(exchange);
		return exchange.getPrincipal()
				.map(Principal::getName)
				.filter(name -> !name.isBlank())
				.map(name -> tier + ":user:" + name)
				.switchIfEmpty(Mono.fromSupplier(() -> tier + ":ip:" + clientAddress(exchange)));
	}

	static String tierOf(ServerWebExchange exchange) {
		Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
		Object tier = route == null ? null : route.getMetadata().get("tier");
		return tier == null ? "api" : tier.toString();
	}

	private String clientAddress(ServerWebExchange exchange) {
		if (trustForwardedFor) {
			String forwarded = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
			if (forwarded != null && !forwarded.isBlank()) {
				return forwarded.split(",")[0].trim();
			}
		}
		InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
		return remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
	}
}

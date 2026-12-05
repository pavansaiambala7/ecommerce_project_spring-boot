package com.shopkart.common.security;

import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.util.matcher.RequestMatcher;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Ignores the bearer token on public paths.
 *
 * <p>A resource server rejects every request carrying an invalid token with 401,
 * even on a path anyone may call. ShopKart treats an invalid token there as no
 * token, and the storefront relies on that: it keeps sending the token it has, so
 * a shopper whose access token expired while browsing would otherwise get 401s on
 * the catalogue itself. On public paths the token is therefore not read at all.
 * Nothing public uses the caller's identity, so nothing is lost by it.
 */
public class PublicPathBearerTokenResolver implements BearerTokenResolver {

	private final DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
	private final RequestMatcher publicPaths;

	public PublicPathBearerTokenResolver(RequestMatcher publicPaths) {
		this.publicPaths = publicPaths;
	}

	@Override
	public String resolve(HttpServletRequest request) {
		return publicPaths.matches(request) ? null : delegate.resolve(request);
	}
}

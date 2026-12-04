package com.shopkart.common.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * The part of every service's filter chain that is the same everywhere: verify
 * the bearer token, ignore it on public paths, keep no session, and answer
 * refusals with the API's JSON envelope. Each service then states its own
 * authorization rules on top.
 *
 * <p>CSRF stays disabled, but only because the chain is stateless and
 * authenticates from an Authorization header. With no ambient cookie credential
 * there is nothing for a cross-site request to ride on.
 */
public final class ResourceServerSecurity {

	private ResourceServerSecurity() {
	}

	public static HttpSecurity apply(HttpSecurity http, RequestMatcher publicPaths, JwtDecoder decoder,
			Converter<Jwt, ? extends AbstractAuthenticationToken> converter,
			RestAuthenticationEntryPoint entryPoint, RestAccessDeniedHandler accessDeniedHandler) throws Exception {
		return http
			.csrf(csrf -> csrf.disable())
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.oauth2ResourceServer(server -> server
				.bearerTokenResolver(new PublicPathBearerTokenResolver(publicPaths))
				.jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter))
				.authenticationEntryPoint(entryPoint)
				.accessDeniedHandler(accessDeniedHandler))
			.exceptionHandling(exception -> exception
				.authenticationEntryPoint(entryPoint)
				.accessDeniedHandler(accessDeniedHandler));
	}
}

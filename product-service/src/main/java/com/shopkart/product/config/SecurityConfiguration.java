package com.shopkart.product.config;

import static org.springframework.security.web.util.matcher.AntPathRequestMatcher.antMatcher;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import com.shopkart.common.security.JwtDecoders;
import com.shopkart.common.security.ResourceServerSecurity;
import com.shopkart.common.security.RestAccessDeniedHandler;
import com.shopkart.common.security.RestAuthenticationEntryPoint;
import com.shopkart.common.security.TokenAuthentication;

/** Product's rules for the catalogue paths, verified against User's published keys. */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfiguration {

	/**
	 * Browsing the catalogue and its departments is public: a shopper has to be
	 * able to see what is for sale before deciding to create an account. A token
	 * sent here is not read, so an expired one cannot turn browsing into a 401.
	 */
	static final RequestMatcher PUBLIC_PATHS = new OrRequestMatcher(
			antMatcher(HttpMethod.GET, "/api/products"),
			antMatcher(HttpMethod.GET, "/api/products/paged"),
			antMatcher(HttpMethod.GET, "/api/products/*"),
			antMatcher(HttpMethod.GET, "/api/products/search"),
			antMatcher(HttpMethod.GET, "/api/products/facets"),
			antMatcher(HttpMethod.GET, "/api/products/suggest"),
			antMatcher(HttpMethod.GET, "/api/categories"),
			antMatcher(HttpMethod.GET, "/api/categories/tree"),
			antMatcher(HttpMethod.GET, "/api/storefront/home"),
			antMatcher(HttpMethod.GET, "/api/search"),
			antMatcher(HttpMethod.GET, "/actuator/health/**"),
			antMatcher(HttpMethod.OPTIONS, "/**"));

	private final RestAuthenticationEntryPoint restAuthenticationEntryPoint;
	private final RestAccessDeniedHandler restAccessDeniedHandler;

	public SecurityConfiguration(RestAuthenticationEntryPoint restAuthenticationEntryPoint,
			RestAccessDeniedHandler restAccessDeniedHandler) {
		this.restAuthenticationEntryPoint = restAuthenticationEntryPoint;
		this.restAccessDeniedHandler = restAccessDeniedHandler;
	}

	@Bean
	JwtDecoder jwtDecoder(@Value("${app.jwt.jwk-set-uri}") String jwkSetUri,
			@Value("${app.jwt.issuer:" + JwtDecoders.DEFAULT_ISSUER + "}") String issuer) {
		return JwtDecoders.fromJwkSet(jwkSetUri, issuer);
	}

	@Bean
	SecurityFilterChain filterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
		ResourceServerSecurity.apply(http, PUBLIC_PATHS, jwtDecoder, TokenAuthentication.converter(),
				restAuthenticationEntryPoint, restAccessDeniedHandler)
			.authorizeHttpRequests(requests -> requests
				.requestMatchers(PUBLIC_PATHS).permitAll()

				// What shoppers did with search results: anyone may report it, but
				// unlike the public paths a token sent here is read, so a signed-in
				// shopper's events carry their id (personalisation needs it).
				.requestMatchers(HttpMethod.POST, "/api/search/events").permitAll()

				// Order, calling as itself: product details and stock.
				.requestMatchers("/internal/**").hasAuthority(TokenAuthentication.AUTHORITY_INTERNAL)

				// Administrative: catalogue mutation, imports, reindexing.
				.requestMatchers(HttpMethod.POST, "/api/products").hasRole("ADMIN")
				.requestMatchers(HttpMethod.PUT, "/api/products/*").hasRole("ADMIN")
				.requestMatchers(HttpMethod.DELETE, "/api/products/*").hasRole("ADMIN")
				.requestMatchers("/api/search/reindex").hasRole("ADMIN")
				.requestMatchers("/api/admin/**").hasRole("ADMIN")

				// Everything else - the assistant, category management - needs a
				// signed-in customer. ROLE_USER rather than merely authenticated,
				// so a service token cannot reach them.
				.anyRequest().hasRole("USER"));
		return http.build();
	}
}

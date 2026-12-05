package com.shopkart.order.config;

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

/**
 * Order's rules: the monolith's, less the user, catalogue and payment paths that
 * moved out with their controllers, verified against User's published keys.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfiguration {

	/** Nothing Order serves is public any more; only CORS preflights. */
	static final RequestMatcher PUBLIC_PATHS = new OrRequestMatcher(
			antMatcher(HttpMethod.GET, "/actuator/health/**"),
			antMatcher(HttpMethod.OPTIONS, "/**"));

	private final RestAuthenticationEntryPoint restAuthenticationEntryPoint;
	private final RestAccessDeniedHandler restAccessDeniedHandler;

	public SecurityConfiguration(RestAuthenticationEntryPoint restAuthenticationEntryPoint,
			RestAccessDeniedHandler restAccessDeniedHandler) {
		this.restAuthenticationEntryPoint = restAuthenticationEntryPoint;
		this.restAccessDeniedHandler = restAccessDeniedHandler;
	}

	/**
	 * User's public keys, fetched from its JWKS endpoint on first use and cached;
	 * a token signed with a key not yet seen triggers one refetch, so User can
	 * rotate its key without restarting anyone.
	 */
	@Bean
	JwtDecoder jwtDecoder(@Value("${app.jwt.jwk-set-uri}") String jwkSetUri,
			@Value("${app.jwt.issuer:" + JwtDecoders.DEFAULT_ISSUER + "}") String issuer) {
		return JwtDecoders.fromJwkSet(jwkSetUri, issuer);
	}

	/**
	 * Stateless JWT chain for the REST API.
	 *
	 * <p>Every {@code /api/**} path used to be {@code permitAll()} with CSRF
	 * disabled, which published the full user table (password hashes included),
	 * allowed anonymous password changes on any account, and left product, order
	 * and refund operations open to the internet.
	 */
	@Bean
	SecurityFilterChain filterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
		ResourceServerSecurity.apply(http, PUBLIC_PATHS, jwtDecoder, TokenAuthentication.converter(),
				restAuthenticationEntryPoint, restAccessDeniedHandler)
			.authorizeHttpRequests(requests -> requests
				.requestMatchers(PUBLIC_PATHS).permitAll()

				// An order's headline facts: Product's assistant asks with the
				// shopper's own token, and the controller shows a shopper only
				// their own orders (MIGRATION_NOTES 4).
				.requestMatchers(HttpMethod.GET, "/internal/orders/*")
					.hasAnyAuthority(TokenAuthentication.AUTHORITY_INTERNAL, TokenAuthentication.ROLE_USER)

				// Other services, calling as themselves.
				.requestMatchers("/internal/**").hasAuthority(TokenAuthentication.AUTHORITY_INTERNAL)


				// Everything else requires a signed-in customer; services
				// additionally enforce per-record ownership. ROLE_USER rather than
				// merely authenticated, so a service token cannot reach them.
				.anyRequest().hasRole("USER"));
		return http.build();
	}
}

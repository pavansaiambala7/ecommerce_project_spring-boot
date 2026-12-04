package com.shopkart.monolith.config;

import static org.springframework.security.web.util.matcher.AntPathRequestMatcher.antMatcher;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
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
 * The monolith no longer signs anyone in: User issues the tokens, and this
 * verifies them against User's published keys. The authorization rules are the
 * monolith's, less the user paths that moved to User with their controllers.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfiguration {

	/**
	 * Public: read-only catalogue access, the payment webhook and config. A token
	 * sent here is not read, so an expired one cannot turn browsing into a 401.
	 */
	static final RequestMatcher PUBLIC_PATHS = new OrRequestMatcher(
			antMatcher(HttpMethod.GET, "/api/products"),
			antMatcher(HttpMethod.GET, "/api/products/paged"),
			antMatcher(HttpMethod.GET, "/api/products/*"),
			// Browsing the catalogue and its departments is public: a shopper
			// has to be able to see what is for sale before deciding to create
			// an account.
			antMatcher(HttpMethod.GET, "/api/products/search"),
			antMatcher(HttpMethod.GET, "/api/products/facets"),
			antMatcher(HttpMethod.GET, "/api/products/suggest"),
			antMatcher(HttpMethod.GET, "/api/categories"),
			antMatcher(HttpMethod.GET, "/api/categories/tree"),
			antMatcher(HttpMethod.GET, "/api/storefront/home"),
			antMatcher(HttpMethod.GET, "/api/search"),
			// Razorpay posts webhooks server-to-server and holds no JWT, so this
			// path cannot require one. It is not unprotected: the handler rejects
			// anything without a valid HMAC signature over the raw body, computed
			// with a secret only Razorpay and this server know.
			antMatcher(HttpMethod.POST, "/api/payments/razorpay/webhook"),
			// Whether online payment is available at all is not a secret, and the
			// storefront needs it before anyone signs in.
			antMatcher(HttpMethod.GET, "/api/payments/razorpay/config"),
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
	@Order(1)
	SecurityFilterChain apiFilterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
		http.securityMatcher("/api/**", "/internal/**");
		ResourceServerSecurity.apply(http, PUBLIC_PATHS, jwtDecoder, TokenAuthentication.converter(),
				restAuthenticationEntryPoint, restAccessDeniedHandler)
			.authorizeHttpRequests(requests -> requests
				.requestMatchers(PUBLIC_PATHS).permitAll()

				// Other services, calling as themselves.
				.requestMatchers("/internal/**").hasAuthority(TokenAuthentication.AUTHORITY_INTERNAL)

				// Administrative: catalogue mutation, reindexing, refunds.
				.requestMatchers(HttpMethod.POST, "/api/products").hasRole("ADMIN")
				.requestMatchers(HttpMethod.PUT, "/api/products/*").hasRole("ADMIN")
				.requestMatchers(HttpMethod.DELETE, "/api/products/*").hasRole("ADMIN")
				.requestMatchers("/api/search/reindex").hasRole("ADMIN")
				.requestMatchers("/api/admin/**").hasRole("ADMIN")
				.requestMatchers("/api/payments/refund/**").hasRole("ADMIN")

				// Everything else requires a signed-in customer; services
				// additionally enforce per-record ownership. ROLE_USER rather than
				// merely authenticated, so a service token cannot reach them.
				.anyRequest().hasRole("USER"));
		return http.build();
	}

	/**
	 * Serves the React single-page app when the monolith is run on its own.
	 *
	 * <p>The bundle itself is public and carries no data: every request for real
	 * data goes to {@code /api/**}, where the chain above enforces authorization.
	 */
	@Bean
	@Order(2)
	SecurityFilterChain storefrontFilterChain(HttpSecurity http) throws Exception {
		http
			// The SPA sends its credentials as a Bearer token, never as a cookie,
			// so there is no session for a cross-site request to ride on.
			.csrf(csrf -> csrf.disable())
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.authorizeHttpRequests(requests -> requests.anyRequest().permitAll());
		return http.build();
	}
}

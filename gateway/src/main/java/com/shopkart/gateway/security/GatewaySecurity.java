package com.shopkart.gateway.security;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.PathPatternParserServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import com.shopkart.gateway.web.ApiErrors;

import reactor.core.publisher.Mono;

/**
 * The gateway checks that a token is genuine before a request reaches any
 * service, so a forged or expired one costs a signature check here rather than
 * a hop and a database connection there. Which role may do what stays with the
 * services, which know their own rules and check the token again themselves.
 */
@Configuration
@EnableWebFluxSecurity
public class GatewaySecurity {

	static final String AUTHENTICATION_REQUIRED = "Authentication required. Supply a valid Bearer token.";

	/**
	 * Every public path of every service. A token sent here is not even read:
	 * the storefront keeps sending whatever token it holds, and an expired one
	 * must not turn browsing or signing in into a 401.
	 */
	static final ServerWebExchangeMatcher PUBLIC_PATHS = new OrServerWebExchangeMatcher(
			post("/api/auth/login"), post("/api/auth/register"), post("/api/auth/refresh"),
			get("/api/products"), get("/api/products/paged"), get("/api/products/*"),
			get("/api/products/search"), get("/api/products/facets"), get("/api/products/suggest"),
			get("/api/categories"), get("/api/categories/tree"), get("/api/storefront/home"),
			get("/api/search"),
			// Razorpay holds no JWT; the webhook is authenticated by its HMAC
			// signature, which Payment verifies over the raw body.
			post("/api/payments/razorpay/webhook"),
			get("/api/payments/razorpay/config"),
			new PathPatternParserServerWebExchangeMatcher("/**", HttpMethod.OPTIONS),
			get("/actuator/health"), get("/actuator/health/**"));

	private static ServerWebExchangeMatcher get(String pattern) {
		return new PathPatternParserServerWebExchangeMatcher(pattern, HttpMethod.GET);
	}

	private static ServerWebExchangeMatcher post(String pattern) {
		return new PathPatternParserServerWebExchangeMatcher(pattern, HttpMethod.POST);
	}

	@Bean
	ReactiveJwtDecoder jwtDecoder(@Value("${app.jwt.jwk-set-uri}") String jwkSetUri,
			@Value("${app.jwt.issuer:jtspringproject}") String issuer) {
		NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri).build();
		decoder.setJwtValidator(
				new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(), new JwtIssuerValidator(issuer)));
		return decoder;
	}

	@Bean
	SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, ReactiveJwtDecoder decoder,
			ApiErrors errors, CorsConfigurationSource corsConfigurationSource) {
		ServerAuthenticationEntryPoint entryPoint = (exchange, ex) -> errors.write(exchange.getResponse(),
				HttpStatus.UNAUTHORIZED, AUTHENTICATION_REQUIRED);
		ServerAccessDeniedHandler deniedHandler = (exchange, ex) -> errors.write(exchange.getResponse(),
				HttpStatus.FORBIDDEN, "You do not have permission to perform this action.");

		ServerBearerTokenAuthenticationConverter bearer = new ServerBearerTokenAuthenticationConverter();
		return http
			.csrf(ServerHttpSecurity.CsrfSpec::disable)
			.httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
			.formLogin(ServerHttpSecurity.FormLoginSpec::disable)
			.logout(ServerHttpSecurity.LogoutSpec::disable)
			.cors(cors -> cors.configurationSource(corsConfigurationSource))
			.oauth2ResourceServer(server -> server
				.bearerTokenConverter(exchange -> PUBLIC_PATHS.matches(exchange)
						.flatMap(match -> match.isMatch() ? Mono.empty() : bearer.convert(exchange)))
				.jwt(jwt -> jwt.jwtDecoder(decoder))
				.authenticationEntryPoint(entryPoint)
				.accessDeniedHandler(deniedHandler))
			.exceptionHandling(exception -> exception
				.authenticationEntryPoint(entryPoint)
				.accessDeniedHandler(deniedHandler))
			.authorizeExchange(exchanges -> exchanges
				.matchers(PUBLIC_PATHS).permitAll()
				.pathMatchers("/api/**").authenticated()
				// Anything else - including /internal/**, which has no route - is
				// let through to fall on the gateway's 404.
				.anyExchange().permitAll())
			.build();
	}

	/**
	 * CORS moved here from the monolith with the same settings: the gateway is
	 * now the only thing a browser talks to. The services no longer answer CORS
	 * themselves, so there is one policy and nothing to keep in step.
	 */
	@Bean
	CorsConfigurationSource corsConfigurationSource(
			@Value("${app.cors.allowed-origins:http://localhost:3000,http://localhost:8080}") List<String> origins,
			@Value("${app.cors.allow-credentials:true}") boolean allowCredentials,
			@Value("${app.cors.max-age-seconds:3600}") long maxAgeSeconds) {
		CorsConfiguration config = new CorsConfiguration();
		if (origins.stream().anyMatch(origin -> origin.contains("*"))) {
			// allowedOriginPatterns is the only form that can be combined with
			// credentials; plain allowedOrigins("*") is rejected by the browser.
			config.setAllowedOriginPatterns(origins);
		} else {
			config.setAllowedOrigins(origins);
		}
		config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
		// Idempotency-Key must be allowed or the browser strips it before it
		// reaches the server - which would silently disable retry protection for
		// any browser calling across origins.
		config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "X-Requested-With",
				"Idempotency-Key"));
		config.setExposedHeaders(List.of("X-RateLimit-Limit", "X-RateLimit-Remaining", "Retry-After",
				"X-Request-Id"));
		config.setAllowCredentials(allowCredentials);
		config.setMaxAge(maxAgeSeconds);
		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", config);
		return source;
	}
}

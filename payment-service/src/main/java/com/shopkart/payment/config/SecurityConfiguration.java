package com.shopkart.payment.config;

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

/** The monolith's rules for the payment paths, verified against User's published keys. */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfiguration {

	static final RequestMatcher PUBLIC_PATHS = new OrRequestMatcher(
			// Razorpay posts webhooks server-to-server and holds no JWT, so this
			// path cannot require one. It is not unprotected: the handler rejects
			// anything without a valid HMAC signature over the raw body, computed
			// with a secret only Razorpay and this server know.
			antMatcher(HttpMethod.POST, "/api/payments/razorpay/webhook"),
			// Whether online payment is available at all is not a secret, and the
			// storefront needs it before anyone signs in.
			antMatcher(HttpMethod.GET, "/api/payments/razorpay/config"),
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
				// Order, calling as itself: cash collected on delivery.
				.requestMatchers("/internal/**").hasAuthority(TokenAuthentication.AUTHORITY_INTERNAL)
				.requestMatchers("/api/payments/refund/**").hasRole("ADMIN")
				// Everything else needs a signed-in customer; services additionally
				// enforce per-record ownership.
				.anyRequest().hasRole("USER"));
		return http.build();
	}
}

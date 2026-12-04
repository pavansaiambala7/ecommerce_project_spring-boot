package com.shopkart.user.config;

import static org.springframework.security.web.util.matcher.AntPathRequestMatcher.antMatcher;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import com.shopkart.common.security.ResourceServerSecurity;
import com.shopkart.common.security.RestAccessDeniedHandler;
import com.shopkart.common.security.RestAuthenticationEntryPoint;
import com.shopkart.common.security.TokenAuthentication;
import com.shopkart.user.security.JwtService;
import com.shopkart.user.security.UserTokenConverter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfiguration {

	/**
	 * Paths anyone may call. A token sent here is not even read, so an expired one
	 * cannot turn a sign-in into a 401.
	 */
	static final RequestMatcher PUBLIC_PATHS = new OrRequestMatcher(
			antMatcher(HttpMethod.POST, "/api/auth/login"),
			antMatcher(HttpMethod.POST, "/api/auth/register"),
			antMatcher(HttpMethod.POST, "/api/auth/refresh"),
			antMatcher(HttpMethod.POST, "/internal/auth/service-token"),
			antMatcher(HttpMethod.GET, "/.well-known/jwks.json"),
			antMatcher(HttpMethod.GET, "/actuator/health/**"),
			antMatcher(HttpMethod.OPTIONS, "/**"));

	private final JwtService jwtService;
	private final UserTokenConverter tokenConverter;
	private final RestAuthenticationEntryPoint restAuthenticationEntryPoint;
	private final RestAccessDeniedHandler restAccessDeniedHandler;

	public SecurityConfiguration(JwtService jwtService, UserTokenConverter tokenConverter,
			RestAuthenticationEntryPoint restAuthenticationEntryPoint,
			RestAccessDeniedHandler restAccessDeniedHandler) {
		this.jwtService = jwtService;
		this.tokenConverter = tokenConverter;
		this.restAuthenticationEntryPoint = restAuthenticationEntryPoint;
		this.restAccessDeniedHandler = restAccessDeniedHandler;
	}

	@Bean
	SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
		ResourceServerSecurity.apply(http, PUBLIC_PATHS, jwtService.decoder(), tokenConverter,
				restAuthenticationEntryPoint, restAccessDeniedHandler)
			.authorizeHttpRequests(requests -> requests
				.requestMatchers(PUBLIC_PATHS).permitAll()

				// Other services, calling as themselves. A user's token never opens
				// these, and a service token opens nothing else.
				.requestMatchers("/internal/**").hasAuthority(TokenAuthentication.AUTHORITY_INTERNAL)

				// Administrative: the user directory. As in the monolith, "/*"
				// also catches /api/users/me; carried over unchanged (MIGRATION_NOTES).
				.requestMatchers(HttpMethod.GET, "/api/users", "/api/users/*").hasRole("ADMIN")

				// Everything else requires a signed-in customer; services
				// additionally enforce per-record ownership. ROLE_USER rather than
				// merely authenticated, so a service token cannot reach them.
				.anyRequest().hasRole("USER"));
		return http.build();
	}
}

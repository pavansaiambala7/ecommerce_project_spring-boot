package com.shopkart.support;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.test.context.support.WithSecurityContextFactory;

import com.shopkart.common.security.CurrentUser;
import com.shopkart.common.security.TokenAuthentication;

/**
 * Builds the caller exactly as {@link TokenAuthentication#converter()} would
 * from a real token with these claims.
 */
public class WithMockAppUserSecurityContextFactory implements WithSecurityContextFactory<WithMockAppUser> {

	@Override
	public SecurityContext createSecurityContext(WithMockAppUser annotation) {
		String role = annotation.admin() ? TokenAuthentication.ROLE_ADMIN : "ROLE_NORMAL";
		List<GrantedAuthority> authorities = TokenAuthentication.authoritiesForRole(role);
		Set<String> roles = new LinkedHashSet<>();
		authorities.forEach(authority -> roles.add(authority.getAuthority()));

		Jwt token = Jwt.withTokenValue("test-token")
				.header("alg", "RS256")
				.subject(String.valueOf(annotation.id()))
				.claim(TokenAuthentication.CLAIM_USERNAME, annotation.username())
				.claim(TokenAuthentication.CLAIM_ROLE, role)
				.issuedAt(Instant.now())
				.expiresAt(Instant.now().plusSeconds(900))
				.build();

		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(TokenAuthentication.authenticated(
				new CurrentUser(annotation.id(), annotation.username(), Set.copyOf(roles)), token, authorities));
		return context;
	}
}

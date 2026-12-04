package com.shopkart.common.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Turns a verified token into the authentication controllers see.
 *
 * <p>User tokens carry the account's single stored role, {@code ROLE_ADMIN} or
 * {@code ROLE_NORMAL}; the authorities are derived from it exactly as the
 * monolith derived them, so every {@code hasRole} rule keeps its meaning. Service
 * tokens carry {@code scope=internal} and get {@code SCOPE_internal} and nothing
 * else.
 *
 * <p>The verified token is kept as the credentials, so a call made on the
 * user's behalf can forward it.
 */
public final class TokenAuthentication {

	public static final String CLAIM_USERNAME = "username";
	public static final String CLAIM_ROLE = "role";
	public static final String CLAIM_SCOPE = "scope";
	public static final String SCOPE_INTERNAL = "internal";
	public static final String ROLE_ADMIN = "ROLE_ADMIN";
	public static final String ROLE_USER = "ROLE_USER";
	public static final String AUTHORITY_INTERNAL = "SCOPE_" + SCOPE_INTERNAL;

	private TokenAuthentication() {
	}

	/**
	 * Administrators also hold ROLE_USER. Previously an admin held only ROLE_ADMIN,
	 * and the storefront rules required ROLE_USER, so administrators were locked
	 * out of every non-admin page.
	 */
	public static List<GrantedAuthority> authoritiesForRole(String role) {
		if (ROLE_ADMIN.equals(role)) {
			return List.of(new SimpleGrantedAuthority(ROLE_ADMIN), new SimpleGrantedAuthority(ROLE_USER));
		}
		return List.of(new SimpleGrantedAuthority(ROLE_USER));
	}

	public static boolean isServiceToken(Jwt jwt) {
		return SCOPE_INTERNAL.equals(jwt.getClaimAsString(CLAIM_SCOPE));
	}

	/** For the services that build the caller from the token alone. */
	public static Converter<Jwt, AbstractAuthenticationToken> converter() {
		return jwt -> {
			if (isServiceToken(jwt)) {
				return authenticated(new ServicePrincipal(jwt.getSubject()), jwt,
						List.of(new SimpleGrantedAuthority(AUTHORITY_INTERNAL)));
			}
			List<GrantedAuthority> authorities = authoritiesForRole(jwt.getClaimAsString(CLAIM_ROLE));
			Set<String> roles = new LinkedHashSet<>();
			authorities.forEach(authority -> roles.add(authority.getAuthority()));
			CurrentUser user = new CurrentUser(Integer.parseInt(jwt.getSubject()),
					jwt.getClaimAsString(CLAIM_USERNAME), Set.copyOf(roles));
			return authenticated(user, jwt, authorities);
		};
	}

	public static UsernamePasswordAuthenticationToken authenticated(Object principal, Jwt jwt,
			Collection<? extends GrantedAuthority> authorities) {
		return UsernamePasswordAuthenticationToken.authenticated(principal, jwt, authorities);
	}
}

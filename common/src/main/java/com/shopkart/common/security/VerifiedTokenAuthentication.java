package com.shopkart.common.security;

import java.util.Collection;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * A caller authenticated by a verified token, keeping that token.
 *
 * <p>Not {@code UsernamePasswordAuthenticationToken}: Spring Security erases a
 * password token's credentials once authentication succeeds, which here would
 * throw away the very token a call on the caller's behalf has to pass on. A JWT
 * is not a secret this service holds - the caller sent it and may send it again
 * - so there is nothing to erase.
 */
public class VerifiedTokenAuthentication extends AbstractAuthenticationToken {

	private static final long serialVersionUID = 1L;

	private final Object principal;
	private final transient Jwt token;

	public VerifiedTokenAuthentication(Object principal, Jwt token,
			Collection<? extends GrantedAuthority> authorities) {
		super(authorities);
		this.principal = principal;
		this.token = token;
		setAuthenticated(true);
	}

	@Override
	public Object getPrincipal() {
		return principal;
	}

	@Override
	public Jwt getCredentials() {
		return token;
	}

	@Override
	public String getName() {
		return token == null ? super.getName() : token.getSubject();
	}
}

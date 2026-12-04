package com.shopkart.user.security;

import java.util.List;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import com.shopkart.common.security.ServicePrincipal;
import com.shopkart.common.security.TokenAuthentication;

/**
 * Builds the caller from a verified token, as the monolith's filter did: the
 * account is loaded fresh, so a token for a deleted account stops working at
 * once and a role change applies on the next request rather than when the token
 * expires. User owns the accounts, so it can afford that lookup; the other
 * services take the token's word for the remaining fifteen minutes.
 */
@Component
public class UserTokenConverter implements Converter<Jwt, AbstractAuthenticationToken> {

	private final AppUserDetailsService userDetailsService;

	public UserTokenConverter(AppUserDetailsService userDetailsService) {
		this.userDetailsService = userDetailsService;
	}

	@Override
	public AbstractAuthenticationToken convert(Jwt jwt) {
		if (TokenAuthentication.isServiceToken(jwt)) {
			return TokenAuthentication.authenticated(new ServicePrincipal(jwt.getSubject()), jwt,
					List.of(new SimpleGrantedAuthority(TokenAuthentication.AUTHORITY_INTERNAL)));
		}
		int userId;
		try {
			userId = Integer.parseInt(jwt.getSubject());
		} catch (NumberFormatException e) {
			throw new BadCredentialsException("Token subject is not a user.");
		}
		try {
			AppUserDetails principal = userDetailsService.loadUserById(userId);
			return TokenAuthentication.authenticated(principal, jwt, principal.getAuthorities());
		} catch (UsernameNotFoundException e) {
			// Token references an account that no longer exists.
			throw new BadCredentialsException("Token references an unknown account.");
		}
	}
}

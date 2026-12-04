package com.shopkart.common.security;

import java.security.interfaces.RSAPublicKey;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Verifiers for User's tokens. Every service checks the signature, the expiry
 * and that User issued the token; the issuer value is the monolith's, so tokens
 * issued before the split still name the same issuer.
 */
public final class JwtDecoders {

	public static final String DEFAULT_ISSUER = "jtspringproject";

	private JwtDecoders() {
	}

	/** For services that fetch User's public keys from its JWKS endpoint. */
	public static NimbusJwtDecoder fromJwkSet(String jwkSetUri, String issuer) {
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
		decoder.setJwtValidator(validators(issuer));
		return decoder;
	}

	/** For User itself, which holds the key and has no need to fetch its own JWKS. */
	public static NimbusJwtDecoder fromPublicKey(RSAPublicKey key, String issuer) {
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key).build();
		decoder.setJwtValidator(validators(issuer));
		return decoder;
	}

	private static OAuth2TokenValidator<Jwt> validators(String issuer) {
		return new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(), new JwtIssuerValidator(issuer));
	}
}

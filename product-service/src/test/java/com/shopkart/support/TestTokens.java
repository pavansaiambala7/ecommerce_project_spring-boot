package com.shopkart.support;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.shopkart.common.security.JwtDecoders;
import com.shopkart.common.security.TokenAuthentication;

/**
 * Real tokens for tests that go through the real filter chain: signed with a
 * key of the test's own, shaped exactly as User issues them, and verified with
 * the same validators the service uses against User's key set.
 */
@TestConfiguration
public class TestTokens {

	private static final RSAKey KEY;
	private static final NimbusJwtEncoder ENCODER;

	static {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			var pair = generator.generateKeyPair();
			KEY = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate())
					.keyID("test").build();
			ENCODER = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(KEY)));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	@Bean
	@Primary
	JwtDecoder testJwtDecoder() throws Exception {
		return JwtDecoders.fromPublicKey(KEY.toRSAPublicKey(), JwtDecoders.DEFAULT_ISSUER);
	}

	public static String serviceToken(String clientId) {
		return encode(JwtClaimsSet.builder().subject(clientId)
				.claim(TokenAuthentication.CLAIM_SCOPE, TokenAuthentication.SCOPE_INTERNAL));
	}

	public static String userToken(int userId, String username, boolean admin) {
		return encode(JwtClaimsSet.builder().subject(String.valueOf(userId))
				.claim(TokenAuthentication.CLAIM_USERNAME, username)
				.claim(TokenAuthentication.CLAIM_ROLE, admin ? TokenAuthentication.ROLE_ADMIN : "ROLE_NORMAL"));
	}

	private static String encode(JwtClaimsSet.Builder claims) {
		Instant now = Instant.now();
		claims.issuer(JwtDecoders.DEFAULT_ISSUER).issuedAt(now).expiresAt(now.plusSeconds(300));
		return ENCODER.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).keyId("test").build(),
				claims.build())).getTokenValue();
	}
}

package com.shopkart.user.security;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.shopkart.common.security.JwtDecoders;
import com.shopkart.common.security.TokenAuthentication;
import com.shopkart.user.model.User;

import jakarta.annotation.PostConstruct;

/**
 * Issues and verifies JWT access tokens.
 *
 * <p>The token subject is the immutable user id rather than the username, so
 * renaming an account does not silently invalidate or, worse, misattribute a
 * live token.
 *
 * <p>Signed with RS256 rather than a shared HMAC secret. With four services
 * verifying tokens, a shared secret would let any one of them - or anyone who
 * read its environment - mint tokens for all of them. Here only User holds the
 * private key; the others fetch the public half from the JWKS endpoint, which
 * can verify a token and nothing more.
 */
@Service
public class JwtService {

	private static final Logger log = LoggerFactory.getLogger(JwtService.class);
	private static final int MIN_KEY_BITS = 2048;

	private final JwtProperties properties;
	private final SecureRandom secureRandom = new SecureRandom();
	private RSAKey signingKey;
	private JwtEncoder encoder;
	private JwtDecoder decoder;

	public JwtService(JwtProperties properties) {
		this.properties = properties;
	}

	@PostConstruct
	void initialiseKey() {
		RSAPrivateCrtKey privateKey;
		String configured = properties.getPrivateKey();
		if (configured != null && !configured.isBlank()) {
			privateKey = parsePrivateKey(configured);
		} else if (properties.isEphemeralKey()) {
			log.warn("No JWT_PRIVATE_KEY configured; signing with a throwaway key. Every restart signs out "
					+ "every user, and a second instance would reject this one's tokens. Never do this in production.");
			privateKey = generateKey();
		} else {
			throw new IllegalStateException(
					"app.jwt.private-key is not configured. Set JWT_PRIVATE_KEY to an RSA private key of at least "
							+ MIN_KEY_BITS + " bits in PKCS#8 PEM form, for example:\n"
							+ "  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048\n"
							+ "Refusing to start with an unauthenticated API.");
		}
		if (privateKey.getModulus().bitLength() < MIN_KEY_BITS) {
			throw new IllegalStateException("app.jwt.private-key must be at least " + MIN_KEY_BITS
					+ " bits; got " + privateKey.getModulus().bitLength() + ".");
		}

		RSAPublicKey publicKey = publicHalf(privateKey);
		try {
			RSAKey unidentified = new RSAKey.Builder(publicKey).privateKey(privateKey).build();
			// The key id is the key's own thumbprint, so it changes exactly when the
			// key does and verifiers holding a stale JWKS know to fetch it again.
			this.signingKey = new RSAKey.Builder(publicKey).privateKey(privateKey)
					.keyID(unidentified.computeThumbprint().toString())
					.build();
		} catch (JOSEException e) {
			throw new IllegalStateException("Could not compute the signing key's thumbprint", e);
		}
		this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(signingKey)));
		this.decoder = JwtDecoders.fromPublicKey(publicKey, properties.getIssuer());
	}

	public String generateAccessToken(User user) {
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
				.subject(String.valueOf(user.getId()))
				.claim(TokenAuthentication.CLAIM_USERNAME, user.getUsername())
				.claim(TokenAuthentication.CLAIM_ROLE, user.getRole())
				.issuer(properties.getIssuer())
				.issuedAt(now)
				.expiresAt(now.plusSeconds(getAccessTokenSeconds()))
				.build();
		return encode(claims);
	}

	/**
	 * A token another service uses to call internal endpoints as itself. It names
	 * the service, not a user, and carries only {@code scope=internal}, so it
	 * opens no user-facing endpoint and no user's data by ownership.
	 */
	public String generateServiceToken(String clientId) {
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
				.subject(clientId)
				.claim(TokenAuthentication.CLAIM_SCOPE, TokenAuthentication.SCOPE_INTERNAL)
				.issuer(properties.getIssuer())
				.issuedAt(now)
				.expiresAt(now.plusSeconds(getServiceTokenSeconds()))
				.build();
		return encode(claims);
	}

	private String encode(JwtClaimsSet claims) {
		JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(signingKey.getKeyID()).build();
		return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
	}

	/**
	 * Generates an opaque refresh token. Refresh tokens are random rather than
	 * signed so that they can be revoked by deleting the stored hash.
	 */
	public String generateRefreshTokenValue() {
		byte[] bytes = new byte[48];
		secureRandom.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/**
	 * Parses and verifies a token.
	 *
	 * @return the verified token, or {@code null} if it is absent, malformed,
	 *         expired or not signed by this service.
	 */
	public Jwt parseToken(String token) {
		if (token == null || token.isBlank()) {
			return null;
		}
		try {
			return decoder.decode(token);
		} catch (JwtException | IllegalArgumentException e) {
			return null;
		}
	}

	public Integer extractUserId(Jwt jwt) {
		if (jwt == null || jwt.getSubject() == null || TokenAuthentication.isServiceToken(jwt)) {
			return null;
		}
		try {
			return Integer.valueOf(jwt.getSubject());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	public String extractUsername(Jwt jwt) {
		return jwt == null ? null : jwt.getClaimAsString(TokenAuthentication.CLAIM_USERNAME);
	}

	/** The public key set every other service verifies with. Never the private half. */
	public Map<String, Object> publicJwkSet() {
		return new JWKSet(signingKey.toPublicJWK()).toJSONObject();
	}

	public JwtDecoder decoder() {
		return decoder;
	}

	public long getAccessTokenSeconds() {
		return properties.getAccessTokenMinutes() * 60;
	}

	public long getServiceTokenSeconds() {
		return properties.getServiceTokenMinutes() * 60;
	}

	public long getRefreshTokenDays() {
		return properties.getRefreshTokenDays();
	}

	/**
	 * Accepts a PEM block, bare base64, or PEM squeezed onto one line with literal
	 * {@code \n} sequences, which is how multi-line values usually survive an
	 * environment variable.
	 */
	static RSAPrivateCrtKey parsePrivateKey(String value) {
		String base64 = value.replace("\\n", "\n")
				.replaceAll("-----(BEGIN|END) [A-Z ]*PRIVATE KEY-----", "")
				.replaceAll("\\s", "");
		try {
			byte[] der = Base64.getDecoder().decode(base64);
			return (RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
		} catch (IllegalArgumentException | GeneralSecurityException | ClassCastException e) {
			throw new IllegalStateException("app.jwt.private-key is not an RSA private key in PKCS#8 form. "
					+ "A key beginning \"BEGIN RSA PRIVATE KEY\" is PKCS#1; convert it with "
					+ "openssl pkcs8 -topk8 -nocrypt.", e);
		}
	}

	private static RSAPublicKey publicHalf(RSAPrivateCrtKey privateKey) {
		try {
			return (RSAPublicKey) KeyFactory.getInstance("RSA")
					.generatePublic(new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("Could not derive the public key", e);
		}
	}

	private static RSAPrivateCrtKey generateKey() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(MIN_KEY_BITS);
			return (RSAPrivateCrtKey) generator.generateKeyPair().getPrivate();
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("RSA is required but unavailable", e);
		}
	}
}

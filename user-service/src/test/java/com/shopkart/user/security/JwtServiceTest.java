package com.shopkart.user.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import com.shopkart.common.security.TokenAuthentication;
import com.shopkart.user.model.User;

class JwtServiceTest {

	private JwtService jwtService;
	private User user;

	static String pem(int bits) {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(bits);
			String body = Base64.getMimeEncoder(64, "\n".getBytes())
					.encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
			return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static JwtService serviceWithKey(String key) {
		JwtProperties properties = new JwtProperties();
		properties.setPrivateKey(key);
		JwtService service = new JwtService(properties);
		service.initialiseKey();
		return service;
	}

	@BeforeEach
	void setUp() {
		jwtService = serviceWithKey(pem(2048));

		user = new User();
		user.setId(42);
		user.setUsername("alice");
		user.setRole(User.ROLE_NORMAL);
	}

	@Test
	void issuesATokenCarryingTheUserId() {
		String token = jwtService.generateAccessToken(user);

		Jwt claims = jwtService.parseToken(token);

		assertNotNull(claims);
		assertEquals(42, jwtService.extractUserId(claims));
		assertEquals("alice", jwtService.extractUsername(claims));
		assertEquals(User.ROLE_NORMAL, claims.getClaimAsString("role"));
		assertEquals("jtspringproject", claims.getClaimAsString("iss"));
	}

	/**
	 * The subject is the immutable id rather than the username, so renaming an
	 * account neither invalidates a live token nor lets it resolve to a different
	 * account that later takes the old name.
	 */
	@Test
	void subjectIsTheIdNotTheUsername() {
		Jwt claims = jwtService.parseToken(jwtService.generateAccessToken(user));

		assertEquals("42", claims.getSubject());
	}

	@Test
	void signsWithRs256AndNamesTheKey() {
		Jwt claims = jwtService.parseToken(jwtService.generateAccessToken(user));

		assertEquals("RS256", claims.getHeaders().get("alg").toString());
		assertNotNull(claims.getHeaders().get("kid"));
	}

	@Test
	void rejectsATamperedToken() {
		String token = jwtService.generateAccessToken(user);
		String tampered = token.substring(0, token.lastIndexOf('.') + 1) + "bogussignature";

		assertNull(jwtService.parseToken(tampered));
	}

	@Test
	void rejectsATokenSignedWithAnotherKey() {
		JwtService otherService = serviceWithKey(pem(2048));

		String foreignToken = otherService.generateAccessToken(user);

		assertNull(jwtService.parseToken(foreignToken));
	}

	@Test
	void rejectsGarbage() {
		assertNull(jwtService.parseToken("not-a-token"));
		assertNull(jwtService.parseToken(""));
		assertNull(jwtService.parseToken(null));
	}

	/** A service token names the service, opens internal endpoints only, and never resolves to a user. */
	@Test
	void serviceTokensCarryTheInternalScopeAndNoUser() {
		Jwt token = jwtService.parseToken(jwtService.generateServiceToken("order"));

		assertEquals("order", token.getSubject());
		assertTrue(TokenAuthentication.isServiceToken(token));
		assertNull(jwtService.extractUserId(token));
		assertNull(token.getClaimAsString("role"));
		assertEquals(300, jwtService.getServiceTokenSeconds());
	}

	/** Only the public half is ever published. */
	@Test
	@SuppressWarnings("unchecked")
	void theKeySetCarriesNoPrivateParts() {
		Map<String, Object> set = jwtService.publicJwkSet();
		Map<String, Object> key = ((List<Map<String, Object>>) set.get("keys")).get(0);

		assertEquals("RSA", key.get("kty"));
		assertNotNull(key.get("n"));
		assertNotNull(key.get("kid"));
		for (String privatePart : List.of("d", "p", "q", "dp", "dq", "qi")) {
			assertFalse(key.containsKey(privatePart), privatePart);
		}
	}

	/** Environment variables often carry PEM on one line with literal \n sequences. */
	@Test
	void acceptsAKeyWithEscapedNewlines() {
		String oneLine = pem(2048).replace("\n", "\\n");

		assertNotNull(serviceWithKey(oneLine).generateAccessToken(user));
	}

	/**
	 * A committed default signing key is equivalent to no authentication, so the
	 * service refuses to initialise without one.
	 */
	@Test
	void refusesToStartWithoutAKey() {
		JwtService service = new JwtService(new JwtProperties());

		IllegalStateException e = assertThrows(IllegalStateException.class, service::initialiseKey);
		assertTrue(e.getMessage().contains("app.jwt.private-key"));
	}

	@Test
	void refusesToStartWithATooShortKey() {
		assertThrows(IllegalStateException.class, () -> serviceWithKey(pem(1024)));
	}

	@Test
	void refusesSomethingThatIsNotAKey() {
		assertThrows(IllegalStateException.class, () -> serviceWithKey("tooshort"));
	}

	@Test
	void anEphemeralKeyIsOnlyUsedWhenAskedFor() {
		JwtProperties properties = new JwtProperties();
		properties.setEphemeralKey(true);
		JwtService service = new JwtService(properties);
		service.initialiseKey();

		assertNotNull(service.parseToken(service.generateAccessToken(user)));
	}

	@Test
	void refreshTokensAreRandom() {
		assertNotEquals(jwtService.generateRefreshTokenValue(), jwtService.generateRefreshTokenValue());
	}
}

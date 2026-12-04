package com.shopkart.user.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT settings. The signing key has no default on purpose: a fallback key
 * committed to source control is equivalent to no authentication at all, so the
 * service refuses to start without one.
 */
@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {

	/**
	 * RSA private key, PKCS#8, PEM or bare base64. Only User holds it; every other
	 * service verifies with the public half from the JWKS endpoint.
	 */
	private String privateKey;

	/**
	 * Generate a throwaway key at startup instead of requiring one. For tests and
	 * a single local instance only: every restart signs out everyone, and two
	 * instances would reject each other's tokens.
	 */
	private boolean ephemeralKey = false;

	/** Lifetime of an access token. */
	private long accessTokenMinutes = 15;

	/** Lifetime of a refresh token. */
	private long refreshTokenDays = 7;

	/** Lifetime of a service-to-service token. */
	private long serviceTokenMinutes = 5;

	private String issuer = "jtspringproject";

	public String getPrivateKey() {
		return privateKey;
	}

	public void setPrivateKey(String privateKey) {
		this.privateKey = privateKey;
	}

	public boolean isEphemeralKey() {
		return ephemeralKey;
	}

	public void setEphemeralKey(boolean ephemeralKey) {
		this.ephemeralKey = ephemeralKey;
	}

	public long getAccessTokenMinutes() {
		return accessTokenMinutes;
	}

	public void setAccessTokenMinutes(long accessTokenMinutes) {
		this.accessTokenMinutes = accessTokenMinutes;
	}

	public long getRefreshTokenDays() {
		return refreshTokenDays;
	}

	public void setRefreshTokenDays(long refreshTokenDays) {
		this.refreshTokenDays = refreshTokenDays;
	}

	public long getServiceTokenMinutes() {
		return serviceTokenMinutes;
	}

	public void setServiceTokenMinutes(long serviceTokenMinutes) {
		this.serviceTokenMinutes = serviceTokenMinutes;
	}

	public String getIssuer() {
		return issuer;
	}

	public void setIssuer(String issuer) {
		this.issuer = issuer;
	}
}

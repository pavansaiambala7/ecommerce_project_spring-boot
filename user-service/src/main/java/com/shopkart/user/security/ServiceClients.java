package com.shopkart.user.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The services allowed to ask for a service token, and their secrets.
 *
 * <p>Configured as {@code SERVICE_CLIENTS=order:secret,payment:secret,...}. An
 * empty list is allowed - User calls nobody and nobody may call it until one is
 * set - but a malformed entry stops startup, because silently dropping a client
 * would surface much later as an unexplained 401 between two services.
 */
@Component
public class ServiceClients {

	private static final int MIN_SECRET_LENGTH = 16;

	private final Map<String, byte[]> secrets = new LinkedHashMap<>();

	public ServiceClients(@Value("${app.service-clients:}") String configured) {
		for (String entry : configured.split(",")) {
			String trimmed = entry.trim();
			if (trimmed.isEmpty()) {
				continue;
			}
			int colon = trimmed.indexOf(':');
			if (colon <= 0 || colon == trimmed.length() - 1) {
				throw new IllegalStateException("app.service-clients entries must be id:secret; got one without "
						+ "a secret or an id.");
			}
			String secret = trimmed.substring(colon + 1);
			if (secret.length() < MIN_SECRET_LENGTH) {
				throw new IllegalStateException("The secret for service client '" + trimmed.substring(0, colon)
						+ "' is shorter than " + MIN_SECRET_LENGTH + " characters.");
			}
			secrets.put(trimmed.substring(0, colon), secret.getBytes(StandardCharsets.UTF_8));
		}
	}

	/**
	 * Compares in constant time, so how long a wrong guess takes to reject says
	 * nothing about how much of it was right. An unknown id is compared against a
	 * dummy for the same reason.
	 */
	public boolean authenticate(String clientId, String secret) {
		if (clientId == null || secret == null) {
			return false;
		}
		byte[] expected = secrets.get(clientId);
		byte[] given = secret.getBytes(StandardCharsets.UTF_8);
		if (expected == null) {
			MessageDigest.isEqual(given, new byte[given.length]);
			return false;
		}
		return MessageDigest.isEqual(expected, given);
	}
}

package com.shopkart.common.client;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import com.shopkart.common.api.ApiResponse;

/**
 * This service's own token for calling other services' internal endpoints.
 *
 * <p>User issues it for five minutes in exchange for this service's client id
 * and secret. It is cached and replaced thirty seconds before it expires, so a
 * call never leaves with a token about to lapse in flight, and User is asked once
 * every few minutes rather than on every call.
 */
public class ServiceTokenProvider {

	static final Duration REFRESH_MARGIN = Duration.ofSeconds(30);

	public record ServiceToken(String accessToken, long expiresIn) {
	}

	private record Cached(String token, Instant refreshAt) {
	}

	private static final ParameterizedTypeReference<ApiResponse<ServiceToken>> RESPONSE =
			new ParameterizedTypeReference<>() {
			};

	private final RestClient userService;
	private final String clientId;
	private final String clientSecret;
	private final Clock clock;
	private volatile Cached cached;

	public ServiceTokenProvider(RestClient userService, String clientId, String clientSecret) {
		this(userService, clientId, clientSecret, Clock.systemUTC());
	}

	ServiceTokenProvider(RestClient userService, String clientId, String clientSecret, Clock clock) {
		// Fail at startup rather than at the first call between services, where a
		// missing secret would look like the other service being down.
		if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
			throw new IllegalStateException("shopkart.service-client.id and .secret must both be set "
					+ "(SERVICE_CLIENT_ID / SERVICE_CLIENT_SECRET), matching an entry in User's SERVICE_CLIENTS.");
		}
		this.userService = userService;
		this.clientId = clientId;
		this.clientSecret = clientSecret;
		this.clock = clock;
	}

	public String token() {
		Cached current = cached;
		if (current != null && clock.instant().isBefore(current.refreshAt())) {
			return current.token();
		}
		synchronized (this) {
			current = cached;
			if (current != null && clock.instant().isBefore(current.refreshAt())) {
				return current.token();
			}
			ServiceToken issued = fetch();
			cached = new Cached(issued.accessToken(),
					clock.instant().plusSeconds(issued.expiresIn()).minus(REFRESH_MARGIN));
			return issued.accessToken();
		}
	}

	private ServiceToken fetch() {
		ApiResponse<ServiceToken> response = userService.post()
				.uri("/internal/auth/service-token")
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("clientId", clientId, "clientSecret", clientSecret))
				.retrieve()
				.body(RESPONSE);
		if (response == null || response.getData() == null) {
			throw new IllegalStateException("User returned no service token");
		}
		return response.getData();
	}
}

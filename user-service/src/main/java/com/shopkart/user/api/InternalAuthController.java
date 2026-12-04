package com.shopkart.user.api;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.user.security.JwtService;
import com.shopkart.user.security.ServiceClients;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/**
 * Tokens for the other services, and the public keys that verify every token.
 *
 * <p>Neither path is routed by the gateway. The service-token endpoint is
 * reachable only on the internal network, and a caller still has to present a
 * client secret; the key set is public by nature, but nothing outside needs it.
 */
@RestController
public class InternalAuthController {

	public record ServiceTokenRequest(@NotBlank String clientId, @NotBlank String clientSecret) {
	}

	public record ServiceTokenResponse(String accessToken, long expiresIn) {
	}

	private final JwtService jwtService;
	private final ServiceClients serviceClients;

	public InternalAuthController(JwtService jwtService, ServiceClients serviceClients) {
		this.jwtService = jwtService;
		this.serviceClients = serviceClients;
	}

	@PostMapping("/internal/auth/service-token")
	public ResponseEntity<ApiResponse<ServiceTokenResponse>> serviceToken(
			@Valid @RequestBody ServiceTokenRequest request) {
		if (!serviceClients.authenticate(request.clientId(), request.clientSecret())) {
			throw new BadCredentialsException("Unknown service client.");
		}
		ServiceTokenResponse token = new ServiceTokenResponse(jwtService.generateServiceToken(request.clientId()),
				jwtService.getServiceTokenSeconds());
		return ResponseEntity.ok(ApiResponse.success(token));
	}

	/** Standard JWK Set document, not wrapped in the envelope: verifiers read it as-is. */
	@GetMapping("/.well-known/jwks.json")
	public Map<String, Object> jwks() {
		return jwtService.publicJwkSet();
	}
}

package com.shopkart.gateway.web;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.common.api.ApiResponse;

import reactor.core.publisher.Mono;

/**
 * Writes the API's error envelope from the gateway, so a refusal the gateway
 * makes itself - 401, 429, 503 - looks exactly like one a service makes and the
 * storefront needs no second code path to read it.
 */
@Component
public class ApiErrors {

	private final ObjectMapper objectMapper;

	public ApiErrors(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	public Mono<Void> write(ServerHttpResponse response, HttpStatusCode status, String message) {
		if (response.isCommitted()) {
			return Mono.empty();
		}
		response.setStatusCode(status);
		response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
		return response.writeWith(Mono.fromCallable(() -> buffer(response, message)));
	}

	private DataBuffer buffer(ServerHttpResponse response, String message) throws JsonProcessingException {
		return response.bufferFactory().wrap(objectMapper.writeValueAsBytes(ApiResponse.error(message)));
	}
}

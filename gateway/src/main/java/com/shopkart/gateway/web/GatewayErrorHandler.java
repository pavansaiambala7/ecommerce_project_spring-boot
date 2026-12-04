package com.shopkart.gateway.web;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

import io.netty.channel.ConnectTimeoutException;
import reactor.core.publisher.Mono;

/**
 * Errors the gateway raises itself, in the API's envelope.
 *
 * <p>The one that matters is a service that cannot be reached: down, restarting,
 * or not answering in time. The shopper gets 503 with a message they can act on,
 * not a stack trace or the framework's own error page, and the storefront reads
 * it like any other refusal.
 */
@Component
@Order(-2)
public class GatewayErrorHandler implements ErrorWebExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GatewayErrorHandler.class);
	static final String UNAVAILABLE = "The service is temporarily unavailable. Please try again shortly.";

	private final ApiErrors errors;

	public GatewayErrorHandler(ApiErrors errors) {
		this.errors = errors;
	}

	@Override
	public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
		String path = exchange.getRequest().getPath().value();
		if (isUnreachable(ex)) {
			log.warn("Upstream unavailable for {} {}: {}", exchange.getRequest().getMethod(), path, ex.toString());
			return errors.write(exchange.getResponse(), HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
		}
		if (ex instanceof ResponseStatusException status) {
			if (status.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
				return errors.write(exchange.getResponse(), status.getStatusCode(),
						"No endpoint for " + exchange.getRequest().getMethod() + " " + path + ".");
			}
			if (status.getStatusCode().is5xxServerError()) {
				log.warn("Gateway error for {}: {}", path, ex.toString());
				return errors.write(exchange.getResponse(), HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
			}
			return errors.write(exchange.getResponse(), status.getStatusCode(),
					status.getReason() != null ? status.getReason() : "The request could not be processed.");
		}
		String errorId = UUID.randomUUID().toString();
		log.error("Unhandled gateway exception [errorId={}]", errorId, ex);
		return errors.write(exchange.getResponse(), HttpStatus.INTERNAL_SERVER_ERROR,
				"An unexpected error occurred. Reference: " + errorId);
	}

	private static boolean isUnreachable(Throwable ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof ConnectException || cause instanceof ConnectTimeoutException
					|| cause instanceof UnknownHostException || cause instanceof TimeoutException) {
				return true;
			}
		}
		return false;
	}
}

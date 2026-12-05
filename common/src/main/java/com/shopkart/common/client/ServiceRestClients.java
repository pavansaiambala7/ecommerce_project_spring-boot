package com.shopkart.common.client;

import java.time.Duration;
import java.util.function.Supplier;

import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import com.shopkart.common.observability.RequestCorrelationFilter;

/**
 * Builds the HTTP clients one service uses to call another.
 *
 * <p>Every client gets the same three things: a two-second limit on connecting
 * and on waiting for an answer, so a hung provider costs a caller seconds rather
 * than a thread forever; this service's own token as the bearer; and the current
 * request id, so one shopper's request can be followed through every service it
 * touched.
 */
public class ServiceRestClients {

	public static final Duration TIMEOUT = Duration.ofSeconds(2);

	private final RestClient.Builder builder;
	private final Supplier<String> serviceToken;

	public ServiceRestClients(RestClient.Builder builder, Supplier<String> serviceToken) {
		this.builder = builder;
		this.serviceToken = serviceToken;
	}

	/** A plain client: timeouts and request id, no credentials. */
	public static RestClient anonymous(RestClient.Builder builder, String baseUrl) {
		return builder.clone()
				.baseUrl(baseUrl)
				.requestFactory(requestFactory())
				.requestInterceptor(requestId())
				.build();
	}

	/** A client that calls {@code baseUrl} as this service. */
	public RestClient serviceClient(String baseUrl) {
		return builder.clone()
				.baseUrl(baseUrl)
				.requestFactory(requestFactory())
				.requestInterceptor(requestId())
				.requestInterceptor((request, body, execution) -> {
					request.getHeaders().setBearerAuth(serviceToken.get());
					return execution.execute(request, body);
				})
				.build();
	}

	/** An {@code @HttpExchange} interface backed by {@link #serviceClient(String)}. */
	public <T> T serviceApi(String baseUrl, Class<T> api) {
		return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(serviceClient(baseUrl)))
				.build()
				.createClient(api);
	}

	/**
	 * A client that calls {@code baseUrl} as the user whose request is being
	 * served, by passing on the token that user sent. For the few calls where the
	 * provider must apply its own per-user checks rather than trust this service.
	 * A call made outside a user's request has no token to pass on, and is refused
	 * here rather than silently sent anonymously.
	 */
	public static RestClient onBehalfOfCaller(RestClient.Builder builder, String baseUrl) {
		return builder.clone()
				.baseUrl(baseUrl)
				.requestFactory(requestFactory())
				.requestInterceptor(requestId())
				.requestInterceptor((request, body, execution) -> {
					Authentication caller = SecurityContextHolder.getContext().getAuthentication();
					if (caller == null || !(caller.getCredentials() instanceof Jwt token)) {
						throw new IllegalStateException("No caller token to pass on to " + request.getURI());
					}
					request.getHeaders().setBearerAuth(token.getTokenValue());
					return execution.execute(request, body);
				})
				.build();
	}

	/** An {@code @HttpExchange} interface backed by {@link #onBehalfOfCaller}. */
	public static <T> T onBehalfOfCallerApi(RestClient.Builder builder, String baseUrl, Class<T> api) {
		return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(onBehalfOfCaller(builder, baseUrl)))
				.build()
				.createClient(api);
	}

	private static SimpleClientHttpRequestFactory requestFactory() {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(TIMEOUT);
		factory.setReadTimeout(TIMEOUT);
		return factory;
	}

	private static ClientHttpRequestInterceptor requestId() {
		return (request, body, execution) -> {
			String requestId = MDC.get(RequestCorrelationFilter.MDC_KEY);
			HttpHeaders headers = request.getHeaders();
			if (requestId != null && !headers.containsKey(RequestCorrelationFilter.HEADER)) {
				headers.set(RequestCorrelationFilter.HEADER, requestId);
			}
			return execution.execute(request, body);
		};
	}
}

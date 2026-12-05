package com.shopkart.common;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceClientProperties;
import com.shopkart.common.client.ServiceRestClients;
import com.shopkart.common.client.ServiceTokenProvider;

import com.shopkart.common.exception.GlobalApiExceptionHandler;
import com.shopkart.common.idempotency.IdempotencyService;
import com.shopkart.common.observability.ObservabilityConfig;
import com.shopkart.common.observability.ServiceTimingAspect;
import com.shopkart.common.security.ApiErrorWriter;
import com.shopkart.common.security.RestAccessDeniedHandler;
import com.shopkart.common.security.RestAuthenticationEntryPoint;

/**
 * Registers common's beans in every servlet service that depends on it.
 *
 * <p>An auto-configuration rather than component scanning, because each service
 * is rooted in its own package and would not scan com.shopkart.common at all;
 * scanning it explicitly in every service as well would register each filter
 * twice. Each piece is conditional on the service actually having the library
 * it builds on, since common declares those dependencies optional.
 */
@AutoConfiguration(after = { JdbcTemplateAutoConfiguration.class, JacksonAutoConfiguration.class,
		RestClientAutoConfiguration.class })
@ConditionalOnWebApplication(type = Type.SERVLET)
@Import({ GlobalApiExceptionHandler.class, ObservabilityConfig.class })
public class CommonAutoConfiguration {

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "org.springframework.security.web.AuthenticationEntryPoint")
	@Import({ ApiErrorWriter.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class })
	static class RestSecurityHandlers {
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
	@Import(ServiceTimingAspect.class)
	static class Timing {
	}

	/**
	 * Outbound calls to other services. Only in a service that has been given a
	 * client id and secret, since without them it cannot obtain a token.
	 */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "io.github.resilience4j.circuitbreaker.CircuitBreaker")
	@ConditionalOnProperty(prefix = "shopkart.service-client", name = "secret")
	@EnableConfigurationProperties(ServiceClientProperties.class)
	static class ServiceClients {

		@Bean
		@ConditionalOnMissingBean
		ServiceTokenProvider serviceTokenProvider(RestClient.Builder builder, ServiceClientProperties properties) {
			return new ServiceTokenProvider(ServiceRestClients.anonymous(builder, properties.getUserServiceUri()),
					properties.getId(), properties.getSecret());
		}

		@Bean
		@ConditionalOnMissingBean
		ServiceRestClients serviceRestClients(RestClient.Builder builder, ServiceTokenProvider tokens) {
			return new ServiceRestClients(builder, tokens::token);
		}
	}

	/**
	 * Retries and circuit breakers, for every service that calls another -
	 * including one that only passes its caller's token on and so has no client
	 * secret of its own.
	 */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "io.github.resilience4j.circuitbreaker.CircuitBreaker")
	static class Resilience {

		@Bean
		@ConditionalOnMissingBean
		RemoteCalls remoteCalls(ObjectMapper objectMapper) {
			return new RemoteCalls(objectMapper);
		}
	}

	/**
	 * Replays of retried requests. Infrastructure, not domain: Order and Payment
	 * both accept an Idempotency-Key, and each keeps its own idempotent_request
	 * table in its own database. Only where there is a database at all.
	 */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "org.springframework.jdbc.core.JdbcTemplate")
	@ConditionalOnBean(JdbcTemplate.class)
	@Import(IdempotencyService.class)
	static class Idempotency {
	}
}

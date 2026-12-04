package com.shopkart.common;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import com.shopkart.common.exception.GlobalApiExceptionHandler;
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
@AutoConfiguration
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
}

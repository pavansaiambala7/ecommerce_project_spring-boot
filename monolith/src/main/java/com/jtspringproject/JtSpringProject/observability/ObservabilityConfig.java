package com.jtspringproject.JtSpringProject.observability;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
public class ObservabilityConfig {

	/**
	 * Registers the correlation filter in front of everything else.
	 *
	 * <p>{@code HIGHEST_PRECEDENCE} rather than the rate limiter's
	 * {@code HIGHEST_PRECEDENCE + 10}, so a request that the limiter rejects
	 * still gets an id. Those are the requests most worth being able to find
	 * afterwards, and a filter that only covers requests which got through
	 * misses every one of them.
	 */
	@Bean
	public FilterRegistrationBean<RequestCorrelationFilter> requestCorrelationFilterRegistration() {
		FilterRegistrationBean<RequestCorrelationFilter> registration =
				new FilterRegistrationBean<>(new RequestCorrelationFilter());
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
		registration.addUrlPatterns("/*");
		registration.setName("requestCorrelationFilter");
		return registration;
	}
}

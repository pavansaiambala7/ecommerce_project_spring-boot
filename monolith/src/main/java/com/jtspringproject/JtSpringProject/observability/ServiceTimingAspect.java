package com.jtspringproject.JtSpringProject.observability;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Logs service calls that take longer than they should.
 *
 * <p>This is the case advice is actually for. Timing a call means the same
 * four lines - read the clock, call, read it again, compare - wrapped around
 * every method worth measuring, and once that is copied into twenty services
 * it is both noise and something that drifts: someone adds an early return and
 * the timing is skipped, someone forgets the try/finally and an exception
 * reports nothing at all. Here it exists once, cannot be forgotten, and covers
 * methods written after it.
 *
 * <p>Combined with {@link RequestCorrelationFilter}, a slow page is one log
 * line naming the method and the request that asked for it.
 */
@Aspect
@Component
public class ServiceTimingAspect {

	private static final Logger log = LoggerFactory.getLogger(ServiceTimingAspect.class);

	private final long slowCallMillis;

	public ServiceTimingAspect(@Value("${app.observability.slow-call-ms:500}") long slowCallMillis) {
		this.slowCallMillis = slowCallMillis;
	}

	/**
	 * Every {@code @Service} in this application, and nothing outside it -
	 * advising Spring's own services would time framework internals for no
	 * benefit and on every call.
	 */
	@Around("within(com.jtspringproject.JtSpringProject..*) "
			+ "&& @within(org.springframework.stereotype.Service)")
	public Object logSlowCalls(ProceedingJoinPoint call) throws Throwable {
		long startedAt = System.nanoTime();
		boolean failed = false;
		try {
			return call.proceed();
		} catch (Throwable t) {
			failed = true;
			throw t;
		} finally {
			// nanoTime, not currentTimeMillis: the wall clock can step backwards
			// over an NTP correction and report a call that finished before it
			// started.
			long millis = (System.nanoTime() - startedAt) / 1_000_000;
			if (millis >= slowCallMillis) {
				// Deliberately no arguments. These methods take passwords,
				// addresses and payment details, and a log is the last place
				// any of that should be duplicated.
				log.warn("Slow call: {}.{} took {} ms{}",
						call.getSignature().getDeclaringType().getSimpleName(),
						call.getSignature().getName(),
						millis,
						failed ? " and then failed" : "");
			}
		}
	}
}

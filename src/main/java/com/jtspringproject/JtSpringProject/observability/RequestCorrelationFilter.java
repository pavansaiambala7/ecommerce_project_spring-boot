package com.jtspringproject.JtSpringProject.observability;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Gives every request an id and puts it in the logging context, so the lines a
 * single request produced can be read together.
 *
 * <p>Without this, diagnosing anything on a busy server means reading
 * interleaved lines from however many requests were in flight and guessing
 * which belong together. With it, one id selects exactly one request's trail
 * through the rate limiter, security, the service layer and back.
 *
 * <p>The id is echoed in the response header, so a client reporting a problem
 * can quote the id of the exact request that failed rather than a timestamp.
 */
public class RequestCorrelationFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Request-Id";

	/** Referenced by {@code logging.pattern.level} in application.properties. */
	public static final String MDC_KEY = "requestId";

	/**
	 * A caller-supplied id is accepted so a request can be followed across a
	 * proxy or a client that already tracks one - but it is logged, so it is
	 * validated first rather than trusted. Without this check a header
	 * containing newlines lets a caller forge whole log lines, and an
	 * unbounded one lets them pad every line of a log file.
	 */
	private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String requestId = correlationIdFor(request);
		MDC.put(MDC_KEY, requestId);
		response.setHeader(HEADER, requestId);
		try {
			chain.doFilter(request, response);
		} finally {
			// Must happen on every path. Servlet containers reuse threads, so a
			// value left behind here reappears on an unrelated request later and
			// attributes its log lines to the wrong one - a bug that only shows
			// up under load, and lies convincingly when it does.
			MDC.remove(MDC_KEY);
		}
	}

	/**
	 * Eight hex characters rather than a full UUID: long enough that a collision
	 * between two requests being read together is not a practical concern, short
	 * enough to stay readable at the front of every log line. This correlates
	 * requests within one service; it is not a distributed trace id.
	 */
	private static String correlationIdFor(HttpServletRequest request) {
		String supplied = request.getHeader(HEADER);
		if (supplied != null && SAFE_ID.matcher(supplied).matches()) {
			return supplied;
		}
		return UUID.randomUUID().toString().substring(0, 8);
	}
}

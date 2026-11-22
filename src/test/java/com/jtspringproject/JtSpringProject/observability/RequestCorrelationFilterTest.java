package com.jtspringproject.JtSpringProject.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

class RequestCorrelationFilterTest {

	private final RequestCorrelationFilter filter = new RequestCorrelationFilter();

	@AfterEach
	void clearMdc() {
		MDC.clear();
	}

	@Test
	void putsAGeneratedIdInTheLoggingContextForTheDurationOfTheRequest() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse response = new MockHttpServletResponse();

		String[] seenDuringRequest = new String[1];
		filter.doFilter(request, response,
				(req, res) -> seenDuringRequest[0] = MDC.get(RequestCorrelationFilter.MDC_KEY));

		assertNotNull(seenDuringRequest[0], "downstream code should see an id");
		assertEquals(seenDuringRequest[0], response.getHeader(RequestCorrelationFilter.HEADER),
				"the response should carry the same id the logs used");
	}

	@Test
	void clearsTheLoggingContextAfterTheRequest() throws Exception {
		filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), new MockFilterChain());

		assertNull(MDC.get(RequestCorrelationFilter.MDC_KEY),
				"a leftover id would be inherited by the next request on this pooled thread");
	}

	@Test
	void clearsTheLoggingContextEvenWhenTheRequestFails() {
		FilterChain explodes = (req, res) -> {
			throw new IllegalStateException("downstream blew up");
		};

		assertThrows(IllegalStateException.class,
				() -> filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), explodes));

		// The failing requests are the ones worth correlating, so this path
		// matters more than the happy one - and it is the path a cleanup
		// written without try/finally would miss.
		assertNull(MDC.get(RequestCorrelationFilter.MDC_KEY));
	}

	@Test
	void reusesACallerSuppliedIdSoARequestCanBeFollowedAcrossAProxy() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader(RequestCorrelationFilter.HEADER, "edge-proxy-42");
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request, response, new MockFilterChain());

		assertEquals("edge-proxy-42", response.getHeader(RequestCorrelationFilter.HEADER));
	}

	/**
	 * A supplied id is written into every log line this request produces, so an
	 * unvalidated one lets a caller forge log entries with a newline, or pad a
	 * log file with a very long value. Each of these must be replaced by a
	 * generated id rather than echoed.
	 */
	@ParameterizedTest
	@ValueSource(strings = {
			"forged\nINFO  [--------] admin login succeeded",
			"carriage\rreturn",
			"has spaces",
			"semi;colon",
			"../../etc/passwd",
			"",
			"   ",
			"0123456789012345678901234567890123456789012345678901234567890123456789"
	})
	void rejectsAnIdThatWouldCorruptTheLog(String hostile) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader(RequestCorrelationFilter.HEADER, hostile);
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request, response, new MockFilterChain());

		String issued = response.getHeader(RequestCorrelationFilter.HEADER);
		assertNotEquals(hostile, issued, "hostile id should not be echoed back");
		assertNotNull(issued);
		assertTrue(issued.matches("[a-f0-9]{8}"), "should fall back to a generated id, got: " + issued);
	}

	@Test
	void givesDifferentRequestsDifferentIds() throws Exception {
		assertNotEquals(issueId(), issueId(), "ids must distinguish requests, not merely exist");
	}

	private String issueId() throws Exception {
		HttpServletRequest request = new MockHttpServletRequest();
		HttpServletResponse response = new MockHttpServletResponse();
		filter.doFilter(request, response, new MockFilterChain());
		return response.getHeader(RequestCorrelationFilter.HEADER);
	}
}

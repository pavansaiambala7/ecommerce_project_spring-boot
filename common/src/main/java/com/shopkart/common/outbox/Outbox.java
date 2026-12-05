package com.shopkart.common.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Writes a message for another service into this service's own database.
 *
 * <p>It must be called inside the transaction that makes the change the message
 * announces - it refuses to run outside one - so the two commit or roll back
 * together. A payment recorded as successful is therefore always followed,
 * sooner or later, by Order hearing of it; and a payment that rolled back never
 * is. Calling Order directly inside the transaction could give neither promise.
 */
public class Outbox {

	private final JdbcTemplate jdbc;
	private final ObjectMapper objectMapper;

	public Outbox(JdbcTemplate jdbc, ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.objectMapper = objectMapper;
	}

	/**
	 * @param destination a key of {@code shopkart.outbox.destinations}, e.g. {@code order}
	 * @param path        the receiver's endpoint, e.g. {@code /internal/orders/7/payment-succeeded}
	 * @param body        serialised to JSON
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void send(String destination, String path, Object body) {
		try {
			jdbc.update("INSERT INTO outbox (destination, path, body) VALUES (?, ?, ?)", destination, path,
					objectMapper.writeValueAsString(body));
		} catch (JsonProcessingException e) {
			throw new IllegalArgumentException("Outbox message body is not serialisable", e);
		}
	}
}

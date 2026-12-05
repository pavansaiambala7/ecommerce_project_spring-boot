package com.shopkart.common.outbox;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.common.client.ServiceRestClients;

/**
 * Delivers outbox messages over HTTP, as this service, until each is answered.
 *
 * <p>Every second it takes a batch of due messages, locked with
 * {@code SKIP LOCKED} so that two instances never send the same one at once, and
 * posts each to its destination:
 * <ul>
 * <li>2xx - delivered.</li>
 * <li>409 - refused: an answer, so not retried; the listener hears of it.</li>
 * <li>any other 4xx - the message itself is wrong; retrying cannot help, so it is
 * parked as DEAD with the error, for a person to look at.</li>
 * <li>5xx, timeout, refused connection - tried again after a backoff that doubles
 * from two seconds up to five minutes. It never gives up: the receiver being
 * down for an hour delays the message by an hour, it does not lose it.</li>
 * </ul>
 * A message whose answer was lost in transit is sent again, so receivers must be
 * idempotent; every receiver here is keyed by payment or order id.
 */
public class OutboxRelay {

	private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
	private static final int BATCH = 20;
	private static final Duration MAX_BACKOFF = Duration.ofMinutes(5);

	private record Message(long id, String destination, String path, String body, int attempts) {
	}

	private final JdbcTemplate jdbc;
	private final TransactionTemplate transactions;
	private final ServiceRestClients clients;
	private final Map<String, String> destinations;
	private final List<OutboxOutcomeListener> listeners;
	private final ObjectMapper objectMapper;
	private final Map<String, RestClient> clientCache = new ConcurrentHashMap<>();

	public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate transactions, ServiceRestClients clients,
			Map<String, String> destinations, List<OutboxOutcomeListener> listeners, ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.transactions = transactions;
		this.clients = clients;
		this.destinations = destinations;
		this.listeners = listeners;
		this.objectMapper = objectMapper;
	}

	@Scheduled(fixedDelayString = "${shopkart.outbox.poll-ms:1000}", initialDelayString = "${shopkart.outbox.poll-ms:1000}")
	public void deliverDue() {
		int delivered;
		do {
			delivered = deliverBatch();
		} while (delivered == BATCH);
	}

	/** @return how many messages were taken, so a full batch can be followed by another at once */
	public int deliverBatch() {
		Integer taken = transactions.execute(status -> {
			List<Message> due = jdbc.query("""
					SELECT id, destination, path, body, attempts FROM outbox
					 WHERE status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP
					 ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED""",
					(rs, row) -> new Message(rs.getLong("id"), rs.getString("destination"), rs.getString("path"),
							rs.getString("body"), rs.getInt("attempts")), BATCH);
			due.forEach(this::deliver);
			return due.size();
		});
		return taken == null ? 0 : taken;
	}

	private void deliver(Message message) {
		String baseUrl = destinations.get(message.destination());
		if (baseUrl == null) {
			finish(message, "DEAD", "No address configured for destination '" + message.destination() + "'");
			return;
		}
		try {
			clientCache.computeIfAbsent(baseUrl, clients::serviceClient).post()
					.uri(message.path())
					.contentType(MediaType.APPLICATION_JSON)
					.body(message.body())
					.retrieve()
					.toBodilessEntity();
			finish(message, "DELIVERED", null);
		} catch (HttpClientErrorException e) {
			String reason = reasonOf(e);
			if (e.getStatusCode().value() == 409) {
				finish(message, "REFUSED", reason);
				log.warn("Outbox message {} to {}{} refused: {}", message.id(), message.destination(),
						message.path(), reason);
				listeners.forEach(listener -> listener.refused(message.destination(), message.path(),
						message.body(), reason));
			} else {
				finish(message, "DEAD", e.getStatusCode().value() + " " + reason);
				log.error("Outbox message {} to {}{} rejected as malformed ({}); parked for inspection",
						message.id(), message.destination(), message.path(), e.getStatusCode().value());
			}
		} catch (RestClientException e) {
			int attempts = message.attempts() + 1;
			long backoffSeconds = Math.min(MAX_BACKOFF.toSeconds(), 1L << Math.min(attempts, 20));
			jdbc.update("""
					UPDATE outbox SET attempts = ?, last_error = ?,
					       next_attempt_at = CURRENT_TIMESTAMP + make_interval(secs => ?)
					 WHERE id = ?""", attempts, truncate(e.getMessage()), backoffSeconds, message.id());
			log.warn("Outbox message {} to {} not delivered (attempt {}), retrying in {}s: {}", message.id(),
					message.destination(), attempts, backoffSeconds, e.getMessage());
		}
	}

	private void finish(Message message, String status, String error) {
		jdbc.update("UPDATE outbox SET status = ?, last_error = ?, finished_at = CURRENT_TIMESTAMP, "
				+ "attempts = attempts + 1 WHERE id = ?", status, truncate(error), message.id());
	}

	private String reasonOf(RestClientResponseException e) {
		try {
			JsonNode body = objectMapper.readTree(e.getResponseBodyAsString());
			if (body != null && body.hasNonNull("message")) {
				return body.get("message").asText();
			}
		} catch (Exception ignored) {
			// Not the envelope.
		}
		return e.getStatusText();
	}

	private static String truncate(String value) {
		return value == null || value.length() <= 500 ? value : value.substring(0, 500);
	}
}

package com.shopkart.common.outbox;

/**
 * Told when a receiver answered a message with a refusal (409): it understood
 * and said no. That is a business outcome the sender may need to act on - Order
 * refusing a payment for a cancelled order means money to return - so it is not
 * retried, and not silently dropped either.
 */
public interface OutboxOutcomeListener {

	void refused(String destination, String path, String body, String reason);
}

package com.shopkart.common.outbox;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where outbox messages go: destination name to base URL, e.g. {@code order=http://order-service:8083}. */
@ConfigurationProperties(prefix = "shopkart.outbox")
public class OutboxProperties {

	/** Off unless a service sends messages; it then also needs the outbox table. */
	private boolean enabled;

	private Map<String, String> destinations = new LinkedHashMap<>();

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public Map<String, String> getDestinations() {
		return destinations;
	}

	public void setDestinations(Map<String, String> destinations) {
		this.destinations = destinations;
	}
}

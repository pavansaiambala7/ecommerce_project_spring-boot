package com.shopkart.common.client;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Who this service is when it calls another, and where User is to ask for its
 * token. The secret has no default: a service without one has no business
 * calling internal endpoints, and gets no client beans at all.
 */
@ConfigurationProperties(prefix = "shopkart.service-client")
public class ServiceClientProperties {

	/** This service's client id, e.g. {@code order}. */
	private String id;

	private String secret;

	/** Base URL of User, which issues service tokens. */
	private String userServiceUri = "http://localhost:8081";

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getSecret() {
		return secret;
	}

	public void setSecret(String secret) {
		this.secret = secret;
	}

	public String getUserServiceUri() {
		return userServiceUri;
	}

	public void setUserServiceUri(String userServiceUri) {
		this.userServiceUri = userServiceUri;
	}
}

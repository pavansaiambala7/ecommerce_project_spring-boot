package com.shopkart.order.client;

import java.util.Collection;
import java.util.List;

import org.springframework.stereotype.Component;

import com.shopkart.common.client.RemoteCalls;
import com.shopkart.common.client.ServiceClientProperties;
import com.shopkart.common.client.ServiceRestClients;

/**
 * Order → User over HTTP. Both calls are reads, so both may be retried; a 404
 * from User comes back as the same ResourceNotFoundException the in-process
 * call threw, so checkout to someone else's address still answers 404.
 */
@Component
class RestUserDirectory implements UserDirectory {

	private static final String PROVIDER = "user";

	private final UserServiceApi api;
	private final RemoteCalls calls;

	RestUserDirectory(ServiceRestClients clients, ServiceClientProperties properties, RemoteCalls calls) {
		this.api = clients.serviceApi(properties.getUserServiceUri(), UserServiceApi.class);
		this.calls = calls;
	}

	@Override
	public List<UserSummary> findUsers(Collection<Integer> userIds) {
		if (userIds.isEmpty()) {
			return List.of();
		}
		return calls.retryable(PROVIDER, () -> api.findUsers(userIds).getData()).stream()
				.map(user -> new UserSummary(user.id(), user.username(), user.email()))
				.toList();
	}

	@Override
	public DeliveryAddress requireAddress(int userId, int addressId) {
		UserServiceApi.InternalAddress address = calls.retryable(PROVIDER,
				() -> api.address(userId, addressId).getData());
		return new DeliveryAddress(address.fullName(), address.phone(), address.line1(), address.line2(),
				address.landmark(), address.city(), address.state(), address.pincode());
	}
}

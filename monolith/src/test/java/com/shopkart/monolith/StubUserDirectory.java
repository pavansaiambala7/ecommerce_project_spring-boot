package com.shopkart.monolith;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.order.client.UserDirectory;

/**
 * User, as the monolith's integration tests see it now that accounts live in
 * another service: the two seeded accounts and an in-memory address book.
 *
 * <p>Picked up by component scanning from the test classpath and marked
 * primary, so every {@code @SpringBootTest} context uses it instead of the REST
 * client, and none of them needs User running. The REST client itself is tested
 * against a stubbed HTTP server in {@code RestUserDirectoryTest}.
 */
@Component
@Primary
public class StubUserDirectory implements UserDirectory {

	/** Seeded by User's data.sql with these ids. */
	public static final int ADMIN = 1;
	public static final int LISA = 2;

	private record Owned(int userId, DeliveryAddress address) {
	}

	private final Map<Integer, UserSummary> users = Map.of(
			ADMIN, new UserSummary(ADMIN, "admin", "admin@nyan.cat"),
			LISA, new UserSummary(LISA, "lisa", "lisa@gmail.com"));
	private final Map<Integer, Owned> addresses = new ConcurrentHashMap<>();
	private final AtomicInteger nextAddressId = new AtomicInteger(1000);

	@Override
	public List<UserSummary> findUsers(Collection<Integer> userIds) {
		return userIds.stream().distinct().map(users::get).filter(user -> user != null).toList();
	}

	@Override
	public DeliveryAddress requireAddress(int userId, int addressId) {
		Owned owned = addresses.get(addressId);
		if (owned == null || owned.userId() != userId) {
			throw new ResourceNotFoundException("Address not found");
		}
		return owned.address();
	}

	/** Saves an address to the user's book and returns its id. */
	public int addAddress(int userId, DeliveryAddress address) {
		int id = nextAddressId.incrementAndGet();
		addresses.put(id, new Owned(userId, address));
		return id;
	}

	/** Edits a saved address, as the shopper would in User's address book. */
	public void replaceAddress(int addressId, DeliveryAddress address) {
		addresses.computeIfPresent(addressId, (id, owned) -> new Owned(owned.userId(), address));
	}
}

package com.shopkart.monolith.wiring;

import java.util.Collection;
import java.util.List;

import org.springframework.stereotype.Component;

import com.shopkart.order.client.UserDirectory;
import com.shopkart.user.model.Address;
import com.shopkart.user.service.AddressService;
import com.shopkart.user.service.userService;

/** Order → User, in process. Replaced by a REST client when User is extracted. */
@Component
class InProcessUserDirectory implements UserDirectory {

	private final userService users;
	private final AddressService addresses;

	InProcessUserDirectory(userService users, AddressService addresses) {
		this.users = users;
		this.addresses = addresses;
	}

	@Override
	public List<UserSummary> findUsers(Collection<Integer> userIds) {
		return users.findByIds(userIds).stream()
				.map(user -> new UserSummary(user.getId(), user.getUsername(), user.getEmail()))
				.toList();
	}

	@Override
	public DeliveryAddress requireAddress(int userId, int addressId) {
		Address address = addresses.requireOwned(userId, addressId);
		return new DeliveryAddress(address.getFullName(), address.getPhone(), address.getLine1(),
				address.getLine2(), address.getLandmark(), address.getCity(), address.getState(),
				address.getPincode());
	}
}

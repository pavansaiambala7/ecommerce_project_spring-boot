package com.shopkart.user.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.user.dto.AddressRequest;
import com.shopkart.user.model.Address;
import com.shopkart.user.support.PostgresTestBase;

/**
 * The address book against real PostgreSQL, where the one-default rule is a
 * partial unique index. Moved from the monolith's StorefrontIntegrationTest
 * with the address book itself; the assertions are unchanged.
 */
@SpringBootTest
@ActiveProfiles("test")
class AddressServiceIntegrationTest extends PostgresTestBase {

	private final AddressService addressService;
	private final userService users;

	AddressServiceIntegrationTest(AddressService addressService, userService users) {
		this.addressService = addressService;
		this.users = users;
	}

	private static AddressRequest address(String name, boolean makeDefault) {
		AddressRequest request = new AddressRequest();
		request.setFullName(name);
		request.setPhone("9876543210");
		request.setLine1("42, 5th Cross");
		request.setLine2("Koramangala");
		request.setCity("Bengaluru");
		request.setState("Karnataka");
		request.setPincode("560034");
		request.setMakeDefault(makeDefault);
		return request;
	}

	@Test
	void addresses_shouldKeepExactlyOneDefaultAndStayPrivate() {
		int owner = users.requireUserByUsername("lisa").getId();
		int other = users.requireUserByUsername("admin").getId();

		Address home = addressService.create(owner, address("Home", false));
		assertTrue(home.isDefaultAddress(), "a first address becomes the default");

		Address office = addressService.create(owner, address("Office", true));
		List<Address> book = addressService.list(owner);
		assertEquals(List.of("Office"), book.stream().filter(Address::isDefaultAddress).map(Address::getFullName).toList());

		addressService.delete(owner, office.getId());
		assertTrue(addressService.list(owner).get(0).isDefaultAddress(), "deleting the default promotes another");

		assertThrows(ResourceNotFoundException.class, () -> addressService.requireOwned(other, home.getId()));
	}
}

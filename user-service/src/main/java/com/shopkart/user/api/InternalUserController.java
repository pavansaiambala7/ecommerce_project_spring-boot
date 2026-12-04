package com.shopkart.user.api;

import java.util.List;
import java.util.Set;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.user.model.Address;
import com.shopkart.user.service.AddressService;
import com.shopkart.user.service.userService;

/**
 * What other services may ask about customers. Service tokens only; see
 * SecurityConfiguration. The shapes are deliberately narrow: no password hash,
 * no role, nothing a caller did not need before the split.
 */
@RestController
@RequestMapping("/internal/users")
public class InternalUserController {

	/** Caps a single lookup, so one call cannot ask for the whole table. */
	static final int MAX_IDS = 500;

	public record InternalUser(int id, String username, String email) {
	}

	public record InternalAddress(int id, int customerId, String fullName, String phone, String line1, String line2,
			String landmark, String city, String state, String pincode) {
	}

	private final userService userService;
	private final AddressService addressService;

	public InternalUserController(userService userService, AddressService addressService) {
		this.userService = userService;
		this.addressService = addressService;
	}

	/** Users by id. Ids that do not exist are simply absent from the result. */
	@GetMapping
	public ResponseEntity<ApiResponse<List<InternalUser>>> findUsers(@RequestParam Set<Integer> ids) {
		if (ids.size() > MAX_IDS) {
			throw new IllegalArgumentException("At most " + MAX_IDS + " ids per request.");
		}
		List<InternalUser> users = userService.findByIds(ids).stream()
				.map(user -> new InternalUser(user.getId(), user.getUsername(), user.getEmail()))
				.toList();
		return ResponseEntity.ok(ApiResponse.success(users));
	}

	/**
	 * One of a user's saved addresses. 404 whether it does not exist or belongs
	 * to someone else; the two are deliberately indistinguishable.
	 */
	@GetMapping("/{userId}/addresses/{addressId}")
	public ResponseEntity<ApiResponse<InternalAddress>> address(@PathVariable int userId,
			@PathVariable int addressId) {
		Address address = addressService.requireOwned(userId, addressId);
		return ResponseEntity.ok(ApiResponse.success(new InternalAddress(address.getId(), userId,
				address.getFullName(), address.getPhone(), address.getLine1(), address.getLine2(),
				address.getLandmark(), address.getCity(), address.getState(), address.getPincode())));
	}
}

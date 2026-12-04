package com.shopkart.order.client;

import java.util.Collection;
import java.util.List;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import com.shopkart.common.api.ApiResponse;

/**
 * User's internal API, as Order calls it. Order's own copy of the shapes: it
 * shares no classes with User, only the JSON.
 */
@HttpExchange("/internal/users")
public interface UserServiceApi {

	@GetExchange
	ApiResponse<List<InternalUser>> findUsers(@RequestParam("ids") Collection<Integer> ids);

	@GetExchange("/{userId}/addresses/{addressId}")
	ApiResponse<InternalAddress> address(@PathVariable("userId") int userId,
			@PathVariable("addressId") int addressId);

	record InternalUser(int id, String username, String email) {
	}

	record InternalAddress(int id, int customerId, String fullName, String phone, String line1, String line2,
			String landmark, String city, String state, String pincode) {
	}
}

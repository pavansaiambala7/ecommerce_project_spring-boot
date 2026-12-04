package com.shopkart.user.dto;

import java.math.BigDecimal;

import com.shopkart.user.model.Address;

/**
 * An address as shown to its owner.
 *
 * <p>Order keeps its own record of the same shape for the copy frozen onto an
 * order. The two are deliberately separate types: sharing one would make User's
 * API contract depend on Order's model, or the reverse.
 */
public record AddressResponse(
		Integer id,
		String fullName,
		String phone,
		String line1,
		String line2,
		String landmark,
		String city,
		String state,
		String pincode,
		BigDecimal latitude,
		BigDecimal longitude,
		boolean isDefault) {

	public static AddressResponse from(Address address) {
		return new AddressResponse(address.getId(), address.getFullName(), address.getPhone(),
				address.getLine1(), address.getLine2(), address.getLandmark(), address.getCity(),
				address.getState(), address.getPincode(), address.getLatitude(), address.getLongitude(),
				address.isDefaultAddress());
	}
}

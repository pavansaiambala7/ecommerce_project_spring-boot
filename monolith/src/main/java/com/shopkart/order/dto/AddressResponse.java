package com.shopkart.order.dto;

import java.math.BigDecimal;

import com.shopkart.order.model.ShippingAddress;

/**
 * The delivery address frozen onto an order, in the same JSON shape as User's
 * address-book entries so the storefront renders both with one component. There
 * is no id, default flag or coordinates on a frozen copy, so those are empty.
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

	/** Null for an order placed before delivery addresses existed. */
	public static AddressResponse from(ShippingAddress shipping) {
		if (shipping == null || shipping.getLine1() == null) {
			return null;
		}
		return new AddressResponse(null, shipping.getName(), shipping.getPhone(), shipping.getLine1(),
				shipping.getLine2(), shipping.getLandmark(), shipping.getCity(), shipping.getState(),
				shipping.getPincode(), null, null, false);
	}
}

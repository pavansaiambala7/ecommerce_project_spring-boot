package com.shopkart.order.client;

import java.util.Collection;
import java.util.List;

import com.shopkart.order.model.ShippingAddress;

/**
 * What Order needs to know about customers, and nothing more.
 *
 * <p>Shaped like User's internal API ({@code GET /internal/users?ids=} and
 * {@code GET /internal/users/{userId}/addresses/{addressId}}) so that the
 * implementation can move from an in-process call to a REST client without
 * Order noticing. Order never sees User's entities.
 */
public interface UserDirectory {

	/** Users by id. Ids that do not exist are simply absent from the result. */
	List<UserSummary> findUsers(Collection<Integer> userIds);

	/**
	 * One of the user's saved addresses.
	 *
	 * @throws com.shopkart.common.exception.ResourceNotFoundException if it does
	 *         not exist or belongs to someone else; the two are deliberately
	 *         indistinguishable, so probing ids reveals nothing
	 */
	DeliveryAddress requireAddress(int userId, int addressId);

	record UserSummary(int id, String username, String email) {
	}

	record DeliveryAddress(String fullName, String phone, String line1, String line2, String landmark,
			String city, String state, String pincode) {

		/**
		 * The copy frozen onto an order. A copy rather than a reference, so editing
		 * or deleting the address later cannot rewrite where a parcel was sent.
		 */
		public ShippingAddress toShippingAddress() {
			ShippingAddress shipping = new ShippingAddress();
			shipping.setName(fullName);
			shipping.setPhone(phone);
			shipping.setLine1(line1);
			shipping.setLine2(line2);
			shipping.setLandmark(landmark);
			shipping.setCity(city);
			shipping.setState(state);
			shipping.setPincode(pincode);
			return shipping;
		}
	}
}

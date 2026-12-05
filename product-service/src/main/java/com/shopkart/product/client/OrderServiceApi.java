package com.shopkart.product.client;

import java.math.BigDecimal;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import com.shopkart.common.api.ApiResponse;

/** Order's internal API, as Product's assistant calls it. Product's own copy of the shape. */
@HttpExchange("/internal/orders")
public interface OrderServiceApi {

	@GetExchange("/{orderId}")
	ApiResponse<InternalOrder> order(@PathVariable("orderId") int orderId);

	record InternalOrder(int id, int customerId, String status, BigDecimal totalAmount, int itemCount) {
	}
}

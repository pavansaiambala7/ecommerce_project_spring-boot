package com.shopkart.order.api;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.shopkart.order.client.UserDirectory;
import com.shopkart.order.client.UserDirectory.UserSummary;
import com.shopkart.order.dto.OrderResponse;
import com.shopkart.order.model.Order;

/**
 * Builds order responses, filling in each customer's username.
 *
 * <p>Usernames belong to User, and Order holds only ids, so they are looked up
 * here - once per response list rather than once per order, which matters for
 * the admin's view of every order in the shop.
 */
@Component
public class OrderResponses {

    private final UserDirectory userDirectory;

    public OrderResponses(UserDirectory userDirectory) {
        this.userDirectory = userDirectory;
    }

    public OrderResponse of(Order order) {
        return of(List.of(order)).get(0);
    }

    public List<OrderResponse> of(List<Order> orders) {
        Set<Integer> customerIds = orders.stream().map(Order::getCustomerId).collect(Collectors.toSet());
        Map<Integer, String> usernames = customerIds.isEmpty() ? Map.of()
                : userDirectory.findUsers(customerIds).stream()
                        .collect(Collectors.toMap(UserSummary::id, UserSummary::username));
        return orders.stream()
                .map(order -> OrderResponse.from(order, usernames.get(order.getCustomerId())))
                .toList();
    }
}

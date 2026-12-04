package com.shopkart.order.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.order.client.UserDirectory;
import com.shopkart.order.dto.OrderRequest;
import com.shopkart.order.dto.OrderResponse;
import com.shopkart.order.model.Order;
import com.shopkart.order.model.OrderItem;
import com.shopkart.order.model.ShippingAddress;
import com.shopkart.order.service.OrderService;
import com.shopkart.user.security.AppUserDetails;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/orders")
public class OrderApiController {

    private final OrderService orderService;
    private final UserDirectory userDirectory;
    private final OrderResponses orderResponses;

    public OrderApiController(OrderService orderService, UserDirectory userDirectory,
            OrderResponses orderResponses) {
        this.orderService = orderService;
        this.userDirectory = userDirectory;
        this.orderResponses = orderResponses;
    }

    /**
     * Places an order for the authenticated caller.
     *
     * <p>The owning user comes from the principal. This used to take a
     * {@code userId} query parameter on an unauthenticated endpoint, so anyone
     * could create orders in anyone else's name.
     */
    @PostMapping
    public ResponseEntity<ApiResponse<OrderResponse>> createOrder(
            @AuthenticationPrincipal AppUserDetails principal,
            @Valid @RequestBody OrderRequest request) {
        List<OrderItem> items = request.getItems().stream()
                .map(line -> new OrderItem(line.getProductId(), line.getQuantity()))
                .toList();
        ShippingAddress shipping = request.getAddressId() == null ? null
                : userDirectory.requireAddress(principal.getId(), request.getAddressId()).toShippingAddress();
        Order order = shipping == null
                ? orderService.createOrder(principal.getId(), items)
                : orderService.createOrder(principal.getId(), items, shipping);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Order created successfully", orderResponses.of(order)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<OrderResponse>> getOrderById(
            @AuthenticationPrincipal AppUserDetails principal,
            @PathVariable int id) {
        Order order = orderService.getOrderForCaller(id, principal.getId(), principal.isAdmin());
        return ResponseEntity.ok(ApiResponse.success(orderResponses.of(order)));
    }

    /** Returns the caller's own orders. */
    @GetMapping("/me")
    public ResponseEntity<ApiResponse<List<OrderResponse>>> getMyOrders(
            @AuthenticationPrincipal AppUserDetails principal) {
        return ResponseEntity.ok(ApiResponse.success(
                orderResponses.of(orderService.getOrdersByUser(principal.getId()))));
    }

    @GetMapping("/user/{userId}")
    @PreAuthorize("hasRole('ADMIN') or #userId == principal.id")
    public ResponseEntity<ApiResponse<List<OrderResponse>>> getOrdersByUser(@PathVariable int userId) {
        return ResponseEntity.ok(ApiResponse.success(orderResponses.of(orderService.getOrdersByUser(userId))));
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<OrderResponse>> updateOrderStatus(
            @PathVariable int id,
            @RequestParam Order.OrderStatus status) {
        Order order = orderService.updateOrderStatus(id, status);
        return ResponseEntity.ok(ApiResponse.success("Order status updated", orderResponses.of(order)));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<ApiResponse<OrderResponse>> cancelOrder(
            @AuthenticationPrincipal AppUserDetails principal,
            @PathVariable int id) {
        Order order = orderService.cancelOrder(id, principal.getId(), principal.isAdmin());
        return ResponseEntity.ok(ApiResponse.success("Order cancelled successfully", orderResponses.of(order)));
    }
}

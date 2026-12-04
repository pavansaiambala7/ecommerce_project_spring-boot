package com.shopkart.common.security;

/**
 * Another ShopKart service calling an internal endpoint with a service token.
 * It is never a user, and holds only {@code SCOPE_internal}.
 */
public record ServicePrincipal(String clientId) {
}

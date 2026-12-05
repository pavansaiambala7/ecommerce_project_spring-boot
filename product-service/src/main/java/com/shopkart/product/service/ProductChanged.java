package com.shopkart.product.service;

/**
 * Published when an administrator creates or edits a product, so whatever
 * derives from its text - the search vector - is rebuilt once the change has
 * committed.
 */
public record ProductChanged(int productId) {
}

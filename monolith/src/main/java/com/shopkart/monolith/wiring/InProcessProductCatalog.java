package com.shopkart.monolith.wiring;

import java.util.Collection;
import java.util.List;

import org.springframework.stereotype.Component;

import com.shopkart.order.client.ProductCatalog;
import com.shopkart.product.service.productService;

/** Order → Product catalogue reads, in process. Replaced when Product is extracted. */
@Component
class InProcessProductCatalog implements ProductCatalog {

	private final productService products;

	InProcessProductCatalog(productService products) {
		this.products = products;
	}

	@Override
	public List<ProductSummary> findProducts(Collection<Integer> productIds) {
		return products.findByIds(productIds).stream()
				.map(product -> new ProductSummary(product.getId(), product.getName(), product.getPrice(),
						product.getMrp(), product.getImage(), product.getQuantity()))
				.toList();
	}
}

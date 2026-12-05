package com.shopkart.product;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The catalogue: departments, products, CSV import, embeddings, hybrid search,
 * suggestions, stock reservations and the shopping assistant. Scheduling drives
 * the embedding job and the suggestion refresh; async runs the re-embedding of
 * an edited product after its transaction commits.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@EnableAsync
public class ProductServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(ProductServiceApplication.class, args);
	}
}

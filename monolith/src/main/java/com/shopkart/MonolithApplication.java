package com.shopkart;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The monolith, while the services are extracted from it one at a time.
 *
 * <p>It sits in the root package so that tests in every module find it, but it
 * scans the modules explicitly rather than everything under the root: common
 * arrives through its auto-configuration, exactly as it will in each extracted
 * service, and scanning it as well would register its filters twice. JPA keeps
 * its default of this package, which covers every module's entities.
 */
@SpringBootApplication(scanBasePackages = { "com.shopkart.user", "com.shopkart.product", "com.shopkart.order",
		"com.shopkart.payment", "com.shopkart.monolith" })
@ConfigurationPropertiesScan({ "com.shopkart.user", "com.shopkart.product", "com.shopkart.order",
		"com.shopkart.payment", "com.shopkart.monolith" })
@EnableScheduling
public class MonolithApplication {

	public static void main(String[] args) {
		SpringApplication.run(MonolithApplication.class, args);
	}
}

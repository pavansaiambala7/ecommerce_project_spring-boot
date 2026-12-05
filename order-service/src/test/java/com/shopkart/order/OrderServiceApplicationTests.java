package com.shopkart.order;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import com.shopkart.support.PostgresTestBase;

/**
 * Boots the full application against a real PostgreSQL with pgvector, which also
 * runs schema.sql and data.sql and then Hibernate's schema validation against them.
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderServiceApplicationTests extends PostgresTestBase {

	@Test
	void contextLoads() {
		// Fails if any bean cannot be constructed, if a migration is broken, or if
		// an entity no longer matches the migrated schema.
	}

}

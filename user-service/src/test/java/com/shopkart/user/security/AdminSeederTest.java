package com.shopkart.user.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import com.shopkart.user.dao.userDao;
import com.shopkart.user.model.User;

/**
 * Bug 6: the demo's admin account was seeded with a password printed in the
 * README. The admin now exists only when SEED_ADMIN_PASSWORD is set, and gets
 * that password, hashed at startup.
 */
class AdminSeederTest {

	private final userDao users = mock(userDao.class);
	private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

	private AdminSeeder seeder(String password) {
		return new AdminSeeder(users, encoder, password, "admin", "admin@shopkart.local");
	}

	@Test
	void withNoPasswordNoAdminIsSeeded() throws Exception {
		seeder("").run(null);

		verify(users, never()).saveUser(any());
	}

	@Test
	void withAPasswordTheAdminIsCreatedAndCanSignInWithIt() throws Exception {
		when(users.getUserByUsername("admin")).thenReturn(null);
		when(users.saveUser(any())).thenAnswer(i -> i.getArgument(0));

		seeder("a-long-admin-password").run(null);

		ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
		verify(users).saveUser(saved.capture());
		assertEquals(User.ROLE_ADMIN, saved.getValue().getRole());
		assertTrue(encoder.matches("a-long-admin-password", saved.getValue().getPassword()));
	}

	/** A database copied from the monolith already has the admin, with the published password. */
	@Test
	void anExistingAdminGetsTheConfiguredPasswordInsteadOfThePublishedOne() throws Exception {
		User existing = new User();
		existing.setUsername("admin");
		existing.setRole(User.ROLE_ADMIN);
		existing.setPassword(encoder.encode("123"));
		when(users.getUserByUsername("admin")).thenReturn(existing);
		when(users.saveUser(any())).thenAnswer(i -> i.getArgument(0));

		seeder("a-long-admin-password").run(null);

		assertTrue(encoder.matches("a-long-admin-password", existing.getPassword()));
		assertFalse(encoder.matches("123", existing.getPassword()));
	}

	@Test
	void aShortPasswordStopsStartup() {
		assertThrows(IllegalStateException.class, () -> seeder("123").run(null));
	}

	@Test
	void theSeedDataNoLongerCarriesAnAdmin() throws Exception {
		String data = Files.readString(Path.of("src/main/resources/data.sql"), StandardCharsets.UTF_8);

		assertFalse(data.contains("ROLE_ADMIN"), "data.sql must not seed an admin");
		assertTrue(data.contains("'lisa'"), "the demo shopper stays");
	}
}

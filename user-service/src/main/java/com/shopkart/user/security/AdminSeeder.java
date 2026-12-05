package com.shopkart.user.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.shopkart.user.dao.userDao;
import com.shopkart.user.model.User;

/**
 * Creates the store's admin account from {@code SEED_ADMIN_PASSWORD}, hashed with
 * BCrypt at startup - and only then.
 *
 * <p>The admin used to be a row in data.sql whose password was printed in the
 * README, so anyone reading it could sign in to the live store as its admin.
 * Now no admin exists unless the operator chooses its password. An admin that
 * already exists - in a database copied from the monolith, with the published
 * password - takes the configured one, so the old password stops working on
 * the first start with the variable set.
 */
@Component
public class AdminSeeder implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(AdminSeeder.class);
	private static final int MIN_LENGTH = 12;

	private final userDao users;
	private final PasswordEncoder passwordEncoder;
	private final String password;
	private final String username;
	private final String email;

	public AdminSeeder(userDao users, PasswordEncoder passwordEncoder,
			@Value("${app.seed.admin-password:}") String password,
			@Value("${app.seed.admin-username:admin}") String username,
			@Value("${app.seed.admin-email:admin@shopkart.local}") String email) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.password = password;
		this.username = username;
		this.email = email;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (password == null || password.isBlank()) {
			log.info("SEED_ADMIN_PASSWORD is not set; no admin account is seeded");
			return;
		}
		if (password.length() < MIN_LENGTH) {
			throw new IllegalStateException("SEED_ADMIN_PASSWORD must be at least " + MIN_LENGTH
					+ " characters: it guards the store's admin account.");
		}
		User admin = users.getUserByUsername(username);
		if (admin == null) {
			admin = new User();
			admin.setUsername(username);
			admin.setEmail(email);
			log.info("Seeding the admin account '{}'", username);
		} else {
			log.info("Setting the admin account '{}' to the configured password", username);
		}
		admin.setRole(User.ROLE_ADMIN);
		admin.setPassword(passwordEncoder.encode(password));
		users.saveUser(admin);
	}
}

package com.shopkart.common.security;

import java.util.Set;

/**
 * The caller, as a service other than User knows them: from the token alone.
 *
 * <p>Replaces User's {@code AppUserDetails} everywhere else. That one is loaded
 * from User's database on each request; a service without that database builds
 * this from the token's claims instead. The getters mirror AppUserDetails, so
 * {@code @PreAuthorize("... #userId == principal.id")} reads the same.
 *
 * <p>The cost, compared with loading the user each time: a deleted or demoted
 * account keeps whatever its token says until the token expires, fifteen minutes
 * at most.
 */
public record CurrentUser(int id, String username, Set<String> roles) {

	public int getId() {
		return id;
	}

	public String getUsername() {
		return username;
	}

	public boolean isAdmin() {
		return roles.contains(TokenAuthentication.ROLE_ADMIN);
	}
}

package com.shopkart.user;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopkart.user.security.JwtService;
import com.shopkart.user.service.userService;
import com.shopkart.user.support.PostgresTestBase;

/**
 * User on its own: sign-in, token rotation, the address book, and the internal
 * endpoints other services call. Real filter chain, real tokens, real database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserServiceIntegrationTest extends PostgresTestBase {

	private static final String ORDER_SECRET = "test-order-secret-0123456789";

	private final MockMvc mockMvc;
	private final ObjectMapper objectMapper;
	private final JwtService jwtService;
	private final userService users;

	UserServiceIntegrationTest(MockMvc mockMvc, ObjectMapper objectMapper, JwtService jwtService,
			userService users) {
		this.mockMvc = mockMvc;
		this.objectMapper = objectMapper;
		this.jwtService = jwtService;
		this.users = users;
	}

	private record Session(String accessToken, String refreshToken, int userId) {
	}

	private Session register() throws Exception {
		String username = "u" + UUID.randomUUID().toString().substring(0, 8);
		JsonNode data = data(mockMvc.perform(post("/api/auth/register")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"" + username + "\",\"email\":\"" + username
						+ "@example.com\",\"password\":\"correct-horse-1\"}"))
				.andExpect(status().isOk())
				.andReturn());
		return new Session(data.get("accessToken").asText(), data.get("refreshToken").asText(),
				users.requireUserByUsername(username).getId());
	}

	private JsonNode data(MvcResult result) throws Exception {
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("data");
	}

	private static String bearer(String token) {
		return "Bearer " + token;
	}

	private String serviceToken() throws Exception {
		return data(mockMvc.perform(post("/internal/auth/service-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"clientId\":\"order\",\"clientSecret\":\"" + ORDER_SECRET + "\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.expiresIn").value(300))
				.andReturn()).get("accessToken").asText();
	}

	private int createAddress(Session session) throws Exception {
		return data(mockMvc.perform(post("/api/addresses")
				.header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken()))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"fullName\":\"Lisa Ray\",\"phone\":\"9876543210\",\"line1\":\"12 MG Road\","
						+ "\"city\":\"Bengaluru\",\"state\":\"Karnataka\",\"pincode\":\"560001\"}"))
				.andExpect(status().isCreated())
				.andReturn()).get("id").asInt();
	}

	// ---------------------------------------------------------------------
	// Sign-in and tokens
	// ---------------------------------------------------------------------

	@Test
	void registeringSignsInAndTheTokenOpensTheAddressBook() throws Exception {
		Session session = register();

		mockMvc.perform(get("/api/addresses").header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(0)));
	}

	@Test
	void loginWithAWrongPasswordIsRefusedWithoutSayingWhy() throws Exception {
		mockMvc.perform(post("/api/auth/login")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"nobody\",\"password\":\"wrongpassword\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.message").value("Invalid credentials."));
	}

	@Test
	void refreshRotatesAndTheOldRefreshTokenStopsWorking() throws Exception {
		Session session = register();
		String body = "{\"refreshToken\":\"" + session.refreshToken() + "\"}";

		JsonNode rotated = data(mockMvc.perform(post("/api/auth/refresh")
				.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isOk())
				.andReturn());

		mockMvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
				.content("{\"refreshToken\":\"" + rotated.get("refreshToken").asText() + "\"}"))
				.andExpect(status().isOk());
	}

	@Test
	void logoutAllRevokesEveryRefreshToken() throws Exception {
		Session session = register();

		mockMvc.perform(post("/api/auth/logout-all")
				.header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken())))
				.andExpect(status().isOk());

		mockMvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
				.content("{\"refreshToken\":\"" + session.refreshToken() + "\"}"))
				.andExpect(status().isUnauthorized());
	}

	/** The storefront keeps sending an expired token; sign-in must not fail because of it. */
	@Test
	void anInvalidTokenIsIgnoredOnPublicPaths() throws Exception {
		mockMvc.perform(post("/api/auth/login")
				.header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"nobody\",\"password\":\"wrongpassword\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.message").value("Invalid credentials."));
	}

	@Test
	void anInvalidTokenIsRefusedWithTheEnvelopeElsewhere() throws Exception {
		mockMvc.perform(get("/api/addresses").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.success").value(false));
	}

	/** Bug 6: the admin exists because SEED_ADMIN_PASSWORD was set, and signs in with exactly that. */
	@Test
	void theSeededAdminSignsInWithTheConfiguredPassword() throws Exception {
		mockMvc.perform(post("/api/auth/login")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"admin\",\"password\":\"test-admin-password-1\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.role").value("ROLE_ADMIN"));
		mockMvc.perform(post("/api/auth/login")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"admin\",\"password\":\"123\"}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void theKeySetIsPublishedWithoutThePrivateKey() throws Exception {
		mockMvc.perform(get("/.well-known/jwks.json"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.keys[0].kty").value("RSA"))
				.andExpect(jsonPath("$.keys[0].kid").exists())
				.andExpect(jsonPath("$.keys[0].d").doesNotExist());
	}

	// ---------------------------------------------------------------------
	// Internal API
	// ---------------------------------------------------------------------

	@Test
	void aServiceWithTheRightSecretGetsATokenAndAWrongSecretDoesNot() throws Exception {
		serviceToken();

		mockMvc.perform(post("/internal/auth/service-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"clientId\":\"order\",\"clientSecret\":\"wrong-secret-0123456789\"}"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(post("/internal/auth/service-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"clientId\":\"nobody\",\"clientSecret\":\"" + ORDER_SECRET + "\"}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void usersAreLookedUpByIdWithAServiceToken() throws Exception {
		Session session = register();

		int adminId = users.requireUserByUsername("admin").getId();
		mockMvc.perform(get("/internal/users").param("ids", String.valueOf(adminId), String.valueOf(session.userId()), "999999")
				.header(HttpHeaders.AUTHORIZATION, bearer(serviceToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(2)))
				.andExpect(jsonPath("$.data[?(@.id == " + adminId + ")].username").value("admin"))
				.andExpect(jsonPath("$.data[*].password").doesNotExist());
	}

	@Test
	void anAddressIsFoundOnlyForItsOwner() throws Exception {
		Session owner = register();
		Session other = register();
		int addressId = createAddress(owner);
		String token = bearer(serviceToken());

		mockMvc.perform(get("/internal/users/{u}/addresses/{a}", owner.userId(), addressId)
				.header(HttpHeaders.AUTHORIZATION, token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.fullName").value("Lisa Ray"))
				.andExpect(jsonPath("$.data.pincode").value("560001"));
		mockMvc.perform(get("/internal/users/{u}/addresses/{a}", other.userId(), addressId)
				.header(HttpHeaders.AUTHORIZATION, token))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.success").value(false));
	}

	@Test
	void aUsersTokenNeverOpensTheInternalApi() throws Exception {
		Session session = register();
		String admin = jwtService.generateAccessToken(users.requireUserByUsername("admin"));

		mockMvc.perform(get("/internal/users").param("ids", "1")
				.header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken())))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/internal/users").param("ids", "1")
				.header(HttpHeaders.AUTHORIZATION, bearer(admin)))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/internal/users").param("ids", "1"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void aServiceTokenNeverOpensTheUserApi() throws Exception {
		mockMvc.perform(get("/api/addresses").header(HttpHeaders.AUTHORIZATION, bearer(serviceToken())))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(serviceToken())))
				.andExpect(status().isForbidden());
	}

	// ---------------------------------------------------------------------
	// Authorization matrix, carried over from the monolith's ApiAuthorizationTest
	// ---------------------------------------------------------------------

	@Test
	void anonymous_cannotListUsers() throws Exception {
		mockMvc.perform(get("/api/users")).andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotReadAUser() throws Exception {
		mockMvc.perform(get("/api/users/1")).andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotChangeAPassword() throws Exception {
		mockMvc.perform(put("/api/users/1")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"admin\",\"email\":\"a@b.com\",\"password\":\"newpassword123\"}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotReadAddresses() throws Exception {
		mockMvc.perform(get("/api/addresses")).andExpect(status().isUnauthorized());
	}

	@Test
	void anonymous_cannotUseTheGeocoder() throws Exception {
		mockMvc.perform(get("/api/geo/pincode/560001")).andExpect(status().isUnauthorized());
	}

	@Test
	void user_cannotListUsers() throws Exception {
		mockMvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(register().accessToken())))
				.andExpect(status().isForbidden());
	}

	/** Regression: reading another account's profile was unrestricted. */
	@Test
	void user_cannotReadAnotherUsersProfile() throws Exception {
		mockMvc.perform(get("/api/users/1").header(HttpHeaders.AUTHORIZATION, bearer(register().accessToken())))
				.andExpect(status().isForbidden());
	}

	@Test
	void user_cannotEditAnotherUsersProfile() throws Exception {
		mockMvc.perform(put("/api/users/1")
				.header(HttpHeaders.AUTHORIZATION, bearer(register().accessToken()))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"admin\",\"email\":\"a@b.com\",\"password\":\"newpassword123\"}"))
				.andExpect(status().isForbidden());
	}

	/** The user directory must never carry password hashes, whoever is asking. */
	@Test
	void admin_mayListUsersWithoutPasswordHashes() throws Exception {
		String admin = jwtService.generateAccessToken(users.requireUserByUsername("admin"));

		mockMvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data[0].username").exists())
				.andExpect(jsonPath("$.data[*].password").doesNotExist());
	}
}

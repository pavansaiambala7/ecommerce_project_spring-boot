package com.shopkart.support;

import org.mockito.Mockito;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Collaborators that {@code @WebMvcTest} slices need but do not provide.
 *
 * <p>The slice has no User to fetch keys from; the tests set the caller
 * directly with {@code @WithMockAppUser}, so the decoder is never asked to
 * verify anything.
 */
@TestConfiguration
public class SliceTestConfig {

	@Bean
	public JwtDecoder jwtDecoder() {
		return Mockito.mock(JwtDecoder.class);
	}
}

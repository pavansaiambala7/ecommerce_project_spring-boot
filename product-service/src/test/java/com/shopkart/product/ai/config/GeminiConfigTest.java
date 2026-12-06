package com.shopkart.product.ai.config;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;

class GeminiConfigTest {

	/**
	 * Search must run with no Gemini key at all. The Gemini client refuses a
	 * blank key when it is built, so building it anyway stopped the whole
	 * service at startup; without a key the assistant's model now fails per
	 * message instead, which the assistant already answers from search results.
	 */
	@Test
	void noKeyStillStartsAndFailsPerMessage() {
		GeminiConfig config = new GeminiConfig();
		ReflectionTestUtils.setField(config, "apiKey", "");
		ReflectionTestUtils.setField(config, "chatModelName", "gemini-2.5-flash");
		ReflectionTestUtils.setField(config, "fallbackModelNames", "");

		ChatLanguageModel model = config.chatLanguageModel();

		assertThrows(IllegalStateException.class, () -> model.generate(List.of(UserMessage.from("hello"))));
	}
}

package com.shopkart.product.ai.config;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.output.Response;

/**
 * Gemini, for the chat assistant only. Search embeds in process (see
 * SearchEmbedderConfig) and works with no GEMINI_API_KEY at all.
 */
@Configuration
public class GeminiConfig {

    private static final Logger log = LoggerFactory.getLogger(GeminiConfig.class);

    @Value("${gemini.api.key}")
    private String apiKey;

    @Value("${gemini.chat.model}")
    private String chatModelName;

    /** Comma-separated models tried in order when the primary one fails. */
    @Value("${gemini.chat.fallback-models:}")
    private String fallbackModelNames;

    /**
     * Gemini 2.5 and later "think" before answering, and those hidden tokens
     * count against this limit - a short reply measured about 600 of them. At
     * the old 1024 a longer answer could be cut off, or come back empty.
     */
    @Value("${gemini.chat.max-output-tokens:4096}")
    private int maxOutputTokens;

    /**
     * The primary chat model with its fallbacks, so one retired or overloaded
     * model does not take the assistant down. See {@link FallbackChatModel}.
     */
    @Bean
    public ChatLanguageModel chatLanguageModel() {
        if (apiKey == null || apiKey.isBlank()) {
            // The Gemini client refuses a blank key at construction, which used
            // to stop the whole service from starting - search and catalogue
            // included. Without a key the assistant answers from search results
            // alone, as it does whenever the model fails.
            log.warn("GEMINI_API_KEY is not set: the chat assistant will answer from search results only");
            return new ChatLanguageModel() {
                @Override
                public Response<AiMessage> generate(List<ChatMessage> messages) {
                    throw new IllegalStateException("No GEMINI_API_KEY configured");
                }
            };
        }
        Set<String> names = new LinkedHashSet<>();
        names.add(chatModelName.strip());
        for (String name : fallbackModelNames.split(",")) {
            if (!name.isBlank()) {
                names.add(name.strip());
            }
        }

        List<FallbackChatModel.Candidate> candidates = new ArrayList<>();
        for (String name : names) {
            candidates.add(new FallbackChatModel.Candidate(name, GoogleAiGeminiChatModel.builder()
                    .apiKey(apiKey)
                    .modelName(name)
                    .temperature(0.7)
                    .maxOutputTokens(maxOutputTokens)
                    .timeout(java.time.Duration.ofSeconds(45))
                    // Retries belong to the fallback: retrying a retired model
                    // three times only delays reaching one that works.
                    .maxRetries(1)
                    .build()));
        }
        return new FallbackChatModel(candidates);
    }
}

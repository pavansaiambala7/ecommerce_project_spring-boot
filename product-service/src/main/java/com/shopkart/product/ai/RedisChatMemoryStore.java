package com.shopkart.product.ai;

import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;

/**
 * The assistant's conversations, kept in Redis rather than in the JVM.
 *
 * <p>In the monolith they lived in a Caffeine cache, so a restart forgot every
 * conversation and a second instance could not continue one the first had
 * started. Each conversation expires an hour after its last turn, as the cache
 * entries did; the cache's cap on the number of sessions becomes Redis's memory
 * limit, which evicts the conversations closest to expiring first.
 *
 * <p>Redis being unavailable degrades the assistant rather than breaking it: it
 * answers each message on its own, without the earlier turns, instead of
 * refusing to answer at all.
 */
@Component
public class RedisChatMemoryStore implements ChatMemoryStore {

	private static final Logger log = LoggerFactory.getLogger(RedisChatMemoryStore.class);
	private static final String PREFIX = "chat:memory:";

	private final StringRedisTemplate redis;
	private final Duration ttl;

	public RedisChatMemoryStore(StringRedisTemplate redis,
			@Value("${app.chat.session-ttl-minutes:60}") long sessionTtlMinutes) {
		this.redis = redis;
		this.ttl = Duration.ofMinutes(sessionTtlMinutes);
	}

	@Override
	public List<ChatMessage> getMessages(Object memoryId) {
		try {
			String json = redis.opsForValue().get(PREFIX + memoryId);
			return json == null ? List.of() : ChatMessageDeserializer.messagesFromJson(json);
		} catch (RuntimeException e) {
			log.warn("Chat memory unavailable, answering without history: {}", e.getMessage());
			return List.of();
		}
	}

	@Override
	public void updateMessages(Object memoryId, List<ChatMessage> messages) {
		try {
			redis.opsForValue().set(PREFIX + memoryId, ChatMessageSerializer.messagesToJson(messages), ttl);
		} catch (RuntimeException e) {
			log.warn("Chat memory unavailable, this turn will not be remembered: {}", e.getMessage());
		}
	}

	@Override
	public void deleteMessages(Object memoryId) {
		try {
			redis.delete(PREFIX + memoryId);
		} catch (RuntimeException e) {
			log.warn("Chat memory unavailable, could not clear session: {}", e.getMessage());
		}
	}
}

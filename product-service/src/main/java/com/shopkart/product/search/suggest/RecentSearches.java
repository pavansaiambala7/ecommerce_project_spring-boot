package com.shopkart.product.search.suggest;

import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.shopkart.product.search.understanding.TextNormaliser;

/**
 * A signed-in shopper's last few searches, newest first, for the search box.
 *
 * <p>In Redis, one list per user, trimmed to {@link #KEEP} and expiring after
 * {@link #TTL} without a new search. Only the shopper sees their own list, and
 * they can clear it. Anonymous shoppers have none: there is no identity to keep
 * it under, and a device-wide list on a shared computer would show one
 * person's searches to the next.
 *
 * <p>Redis being down loses the feature, never the search: recording and
 * reading swallow the failure, like the assistant's conversation memory.
 */
@Component
public class RecentSearches {

	private static final Logger log = LoggerFactory.getLogger(RecentSearches.class);

	static final int KEEP = 8;
	static final Duration TTL = Duration.ofDays(90);
	private static final String PREFIX = "search:recent:";

	private final StringRedisTemplate redis;

	public RecentSearches(StringRedisTemplate redis) {
		this.redis = redis;
	}

	public void record(int userId, String rawQuery) {
		String q = TextNormaliser.normalise(rawQuery);
		if (q.isEmpty() || q.length() > SearchQueryLog.MAX_LENGTH) {
			return;
		}
		String key = PREFIX + userId;
		try {
			// Remove first, so searching "iphone" again moves it to the top
			// instead of listing it twice.
			redis.opsForList().remove(key, 0, q);
			redis.opsForList().leftPush(key, q);
			redis.opsForList().trim(key, 0, KEEP - 1);
			redis.expire(key, TTL);
		} catch (RuntimeException e) {
			log.debug("Recent search not recorded: {}", e.getMessage());
		}
	}

	public List<String> list(int userId) {
		try {
			List<String> items = redis.opsForList().range(PREFIX + userId, 0, KEEP - 1);
			return items == null ? List.of() : items;
		} catch (RuntimeException e) {
			log.debug("Recent searches unavailable: {}", e.getMessage());
			return List.of();
		}
	}

	/**
	 * Unlike the rest, a failure here is not swallowed: a shopper who asked for
	 * their history to be deleted must be told if it was not.
	 */
	public void clear(int userId) {
		redis.delete(PREFIX + userId);
	}
}

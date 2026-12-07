package com.shopkart.product.search.suggest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RecentSearchesTest {

	@Mock
	private StringRedisTemplate redis;

	@Mock
	private ListOperations<String, String> lists;

	private RecentSearches recent;

	@BeforeEach
	void setUp() {
		when(redis.opsForList()).thenReturn(lists);
		recent = new RecentSearches(redis);
	}

	@Test
	void aRepeatedSearchMovesToTheTopInsteadOfAppearingTwice() {
		recent.record(7, "  IPhone 15 ");

		InOrder order = inOrder(lists, redis);
		order.verify(lists).remove("search:recent:7", 0, "iphone 15");
		order.verify(lists).leftPush("search:recent:7", "iphone 15");
		order.verify(lists).trim("search:recent:7", 0, RecentSearches.KEEP - 1);
		order.verify(redis).expire("search:recent:7", RecentSearches.TTL);
	}

	@Test
	void anEmptySearchIsNotKept() {
		recent.record(7, "   ");

		verify(lists, never()).leftPush(anyString(), anyString());
	}

	@Test
	void redisBeingDownLosesTheListNotTheSearch() {
		when(lists.range(anyString(), anyLong(), anyLong()))
				.thenThrow(new RedisConnectionFailureException("down"));
		when(lists.leftPush(anyString(), anyString())).thenThrow(new RedisConnectionFailureException("down"));

		recent.record(7, "iphone"); // no exception
		assertEquals(List.of(), recent.list(7));
	}

	@Test
	void aFailedClearIsReportedNotHidden() {
		when(redis.delete(any(String.class))).thenThrow(new RedisConnectionFailureException("down"));

		assertThrows(RedisConnectionFailureException.class, () -> recent.clear(7));
	}
}

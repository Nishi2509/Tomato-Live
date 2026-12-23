package com.tomatolive.dispatch.surge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

class SurgeStoreTests {

    @Test
    void redisFailureOnTheLevelLookupIsNormalNotAnException() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForHash()).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(new SurgeStore(redis).levelOf("tdr1v")).isEqualTo(SurgeLevel.NORMAL);
    }

    @Test
    void redisFailureOnTheCellListIsEmpty() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.scan(org.mockito.ArgumentMatchers.any())).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(new SurgeStore(redis).cells()).isEmpty();
    }

    @Test
    void aNullCellIsNormal() {
        assertThat(new SurgeStore(mock(StringRedisTemplate.class)).levelOf(null))
                .isEqualTo(SurgeLevel.NORMAL);
    }
}

package com.hmdp.utils;

import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static com.hmdp.constant.RedisConstants.CACHE_NULL_TTL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CacheClientTest {

    @Test
    void queryWithPassThroughAndLogicalExpireReturnsNullWhenEmptyValueCached() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("cache:shop:1")).thenReturn("");
        CacheClient cacheClient = new CacheClient(redisTemplate);
        Function<Long, Shop> dbFallback = id -> {
            throw new AssertionError("命中空值缓存时不应该查询数据库");
        };

        Shop shop = cacheClient.queryWithPassThroughAndLogicalExpire(
                "cache:shop:", 1L, Shop.class, 30L, TimeUnit.MINUTES, dbFallback
        );

        assertNull(shop);
    }

    @Test
    void queryWithPassThroughAndLogicalExpireCachesEmptyValueWhenDbMisses() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("cache:shop:1")).thenReturn(null);
        when(valueOperations.setIfAbsent(eq("lock:shop:1"), anyString(), eq(10L), eq(TimeUnit.SECONDS))).thenReturn(true);
        CacheClient cacheClient = new CacheClient(redisTemplate);

        Shop shop = cacheClient.queryWithPassThroughAndLogicalExpire(
                "cache:shop:", 1L, Shop.class, 30L, TimeUnit.MINUTES, id -> null
        );

        assertNull(shop);
        verify(valueOperations).set("cache:shop:1", "", CACHE_NULL_TTL, TimeUnit.MINUTES);
        verifyUnlock(redisTemplate, valueOperations, 1);
    }

    @Test
    void queryWithPassThroughAndLogicalExpireReturnsStaleValueAndRebuildsExpiredCache() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("cache:shop:1")).thenReturn(expiredShopJson(1L));
        when(valueOperations.setIfAbsent(eq("lock:shop:1"), anyString(), eq(10L), eq(TimeUnit.SECONDS))).thenReturn(true);
        CacheClient cacheClient = new CacheClient(redisTemplate);
        AtomicInteger dbQueryCount = new AtomicInteger();

        Shop shop = cacheClient.queryWithPassThroughAndLogicalExpire(
                "cache:shop:", 1L, Shop.class, 30L, TimeUnit.MINUTES, id -> {
                    dbQueryCount.incrementAndGet();
                    return shop(1L, "新店铺");
                }
        );

        assertEquals("旧店铺", shop.getName());
        verifyUnlock(redisTemplate, valueOperations, 1);
        assertEquals(1, dbQueryCount.get());
        verify(valueOperations, never()).set(eq("cache:shop:1"), eq(""), eq(CACHE_NULL_TTL), eq(TimeUnit.MINUTES));
    }

    @Test
    void queryWithPassThroughAndLogicalExpireRetriesWhenCacheMissAndLockIsBusy() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("cache:shop:1")).thenReturn(null);
        when(valueOperations.setIfAbsent(eq("lock:shop:1"), anyString(), eq(10L), eq(TimeUnit.SECONDS)))
                .thenReturn(false, true);
        CacheClient cacheClient = new CacheClient(redisTemplate);

        Shop shop = cacheClient.queryWithPassThroughAndLogicalExpire(
                "cache:shop:", 1L, Shop.class, 30L, TimeUnit.MINUTES, id -> shop(1L, "新店铺")
        );

        assertEquals("新店铺", shop.getName());
        verifyUnlock(redisTemplate, valueOperations, 2);
    }

    @Test
    void releasesWithOriginalTokenWhenDbQueryFails() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("lock:shop:1"), anyString(), eq(10L), eq(TimeUnit.SECONDS))).thenReturn(true);
        CacheClient cacheClient = new CacheClient(redisTemplate);

        assertThrows(IllegalStateException.class, () -> cacheClient.queryWithPassThroughAndLogicalExpire(
                "cache:shop:", 1L, Shop.class, 30L, TimeUnit.MINUTES, id -> {
                    throw new IllegalStateException("数据库暂不可用");
                }));

        verifyUnlock(redisTemplate, valueOperations, 1);
    }

    private void verifyUnlock(StringRedisTemplate redisTemplate, ValueOperations<String, String> values, int attempts) {
        ArgumentCaptor<String> tokens = ArgumentCaptor.forClass(String.class);
        verify(values, times(attempts)).setIfAbsent(eq("lock:shop:1"), tokens.capture(), eq(10L), eq(TimeUnit.SECONDS));
        List<String> issued = tokens.getAllValues();
        assertEquals(attempts, issued.stream().distinct().count());
        String acquired = tokens.getValue();
        assertNotEquals("1", acquired);
        verify(redisTemplate, timeout(2000)).execute(isA(RedisScript.class),
                eq(Collections.singletonList("lock:shop:1")), eq(acquired));
        verify(redisTemplate, never()).delete("lock:shop:1");
    }

    private String expiredShopJson(Long id) {
        RedisData redisData = new RedisData();
        redisData.setData(shop(id, "旧店铺"));
        redisData.setExpireTime(LocalDateTime.now().minusSeconds(1));
        return JSONUtil.toJsonStr(redisData);
    }

    private Shop shop(Long id, String name) {
        Shop shop = new Shop();
        shop.setId(id);
        shop.setName(name);
        return shop;
    }

}

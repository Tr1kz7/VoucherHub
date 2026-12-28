package com.hmdp.utils;

import com.hmdp.entity.Shop;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.hmdp.constant.RedisConstants.LOCK_SHOP_KEY;
import static org.junit.jupiter.api.Assertions.*;

/** 指定本机测试 Redis 的端口，使用独立的随机 key 验证实际 Lua 解锁行为。 */
@EnabledIfEnvironmentVariable(named = "CACHE_LOCK_TEST_REDIS_PORT", matches = "[0-9]+")
class CacheRebuildLockIntegrationTest {
    @Test
    void expiredRebuildCannotReleaseSuccessorsLock() {
        int port = Integer.parseInt(System.getenv("CACHE_LOCK_TEST_REDIS_PORT"));
        LettuceConnectionFactory factory = new LettuceConnectionFactory("127.0.0.1", port);
        factory.afterPropertiesSet();
        String id = UUID.randomUUID().toString();
        String lockKey = LOCK_SHOP_KEY + id;
        String prefix = "test:cache:shop:";
        String successor = UUID.randomUUID().toString();
        try {
            StringRedisTemplate redis = new StringRedisTemplate(factory);
            CacheClient client = new CacheClient(redis);
            try {
                client.queryWithPassThroughAndLogicalExpire(prefix, id, Shop.class, 30L, TimeUnit.MINUTES, key -> {
                    // 在 A 回源期间让锁立即过期，模拟 B 随后抢到同一个 key。
                    assertNotNull(redis.opsForValue().get(lockKey));
                    assertTrue(redis.expire(lockKey, 0, TimeUnit.SECONDS));
                    assertTrue(redis.opsForValue().setIfAbsent(lockKey, successor, 10, TimeUnit.SECONDS));
                    return null;
                });
                assertEquals(successor, redis.opsForValue().get(lockKey));

                // 正常完成的重建仍然需要释放自己的锁。
                redis.delete(Arrays.asList(lockKey, prefix + id));
                client.queryWithPassThroughAndLogicalExpire(prefix, id, Shop.class, 30L, TimeUnit.MINUTES, key -> null);
                assertNull(redis.opsForValue().get(lockKey));
            } finally {
                redis.delete(Arrays.asList(lockKey, prefix + id));
            }
        } finally {
            factory.destroy();
        }
    }
}

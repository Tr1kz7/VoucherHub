package com.hmdp.utils;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.hmdp.constant.RedisConstants.*;

/**
* 封装Redis的工具类
* */
@Slf4j
@Component
public class CacheClient {

    private final StringRedisTemplate stringRedisTemplate;
    public CacheClient(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /**
     * 将Java对象序列化为Json存储在String类型的Key中，设置TTL
     * */
    public void setObject2Redis(String key, Object value, Long ttl, TimeUnit timeUnit){
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value), ttl, timeUnit);
    }

    /**
     * 将Java对象序列化为Json存储在String类型的Key中，设置逻辑过期时间
     * */
    public void setObject2RedisWithLogicalExpire(String key, Object value, Long ttlGrowth, TimeUnit timeUnit){
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(timeUnit.toSeconds(ttlGrowth)));
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }

    /**
     * 解决缓存穿透
     * */
    public <R,ID> R queryByIdWithPassThrough(String keyPrefix, ID id, Class<R> type,Long ttl, TimeUnit timeUnit,
                                             Function<ID,R> dbFallBack){
        String key = keyPrefix + id;
        //1.从redis查询
        String Json = stringRedisTemplate.opsForValue().get(key);
        //2.redis判断是否存在
        if(StrUtil.isNotBlank(Json)){
            //3.redis中存在，直接返回
            return JSONUtil.toBean(Json, type);
        }
        //4.命中是否为空值
        if(Json != null){
            return null;
        }
        //5.redis中没有，从数据库查询
        R r = dbFallBack.apply(id);
        //6.数据库不存在，直接返回错误信息
        if(r == null){
            //7.将空值写入redis
            stringRedisTemplate.opsForValue().set(key, "",CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }
        //8.数据存在，存入redis
        this.setObject2Redis(key,r,ttl,timeUnit );
        //9.返回结果
        return r;
    }

    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    /**
     * 同时处理缓存穿透和缓存击穿。
     *
     * 1. 命中空字符串，说明数据库没有这条数据，直接返回，防止缓存穿透。
     * 2. 命中逻辑过期数据，先返回旧值，再异步重建，防止热点 key 击穿数据库。
     * 3. Redis 完全未命中时，使用互斥锁查询数据库并写入缓存，避免大量请求同时查库。
     */
    public <R,ID> R queryWithPassThroughAndLogicalExpire(String keyPrefix, ID id, Class<R> type, Long ttl,
                                                         TimeUnit timeUnit, Function<ID,R> dbFallBack) {
        // 拼接业务缓存 key，例如 cache:shop:1。
        String key = keyPrefix + id;
        // 先查 Redis。这里可能拿到三种结果：正常 JSON、空字符串、null。
        String json = stringRedisTemplate.opsForValue().get(key);

        if (StrUtil.isNotBlank(json)) {
            // 非空字符串表示命中正常业务数据，数据里包含真实对象和逻辑过期时间。
            RedisData redisData = JSONUtil.toBean(json, RedisData.class);
            R r = JSONUtil.toBean((JSONObject) redisData.getData(), type);
            LocalDateTime expireTime = redisData.getExpireTime();
            if (expireTime.isAfter(LocalDateTime.now())) {
                // 逻辑时间没过期，说明缓存可直接使用，不需要访问数据库。
                return r;
            }

            // 逻辑时间已过期：先把旧数据返回给用户，再尝试后台重建缓存。
            rebuildCacheWhenExpired(key, keyPrefix, id, ttl, timeUnit, dbFallBack);
            return r;
        }

        if (json != null) {
            // Redis 命中空字符串，说明数据库查过也不存在，直接返回，避免缓存穿透。
            return null;
        }

        // Redis 完全未命中，走互斥锁查库，避免同一热点 key 同时打到数据库。
        return rebuildCacheWhenMiss(keyPrefix, key, id, type, ttl, timeUnit, dbFallBack);
    }

    private <R,ID> void rebuildCacheWhenExpired(String key, String keyPrefix, ID id, Long ttl, TimeUnit timeUnit,
                                                Function<ID,R> dbFallBack) {
        // 过期缓存重建只允许一个线程执行，其他线程继续返回旧值。
        boolean flag = tryLock(LOCK_SHOP_KEY + id);
        if (!flag) {
            return;
        }
        CACHE_REBUILD_EXECUTOR.submit(() -> {
            try {
                // 拿到锁的线程异步查数据库，避免请求线程被数据库查询拖慢。
                R r = dbFallBack.apply(id);
                if (r == null) {
                    // 重建时发现数据库也没有数据，写空值缓存，后续请求直接挡住。
                    stringRedisTemplate.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
                    return;
                }
                // 数据存在则写入带逻辑过期时间的缓存，下次请求可直接命中。
                this.setObject2RedisWithLogicalExpire(keyPrefix + id, r, ttl, timeUnit);
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                // 无论重建成功还是失败，都释放互斥锁，避免后续请求一直无法重建。
                unLock(LOCK_SHOP_KEY + id);
            }
        });
    }

    private <R,ID> R rebuildCacheWhenMiss(String keyPrefix, String key, ID id, Class<R> type, Long ttl,
                                          TimeUnit timeUnit, Function<ID,R> dbFallBack) {
        String lockKey = LOCK_SHOP_KEY + id;
        boolean isLock = false;
        try {
            // Redis 未命中时先抢锁，只有抢到锁的线程允许查数据库。
            isLock = tryLock(lockKey);
            if (!isLock) {
                // 没抢到锁说明其他线程正在重建，短暂等待后重新走完整查询流程。
                Thread.sleep(50);
                return queryWithPassThroughAndLogicalExpire(keyPrefix, id, type, ttl, timeUnit, dbFallBack);
            }

            // 抢到锁后查询数据库，这是 Redis 未命中时唯一允许访问数据库的路径。
            R r = dbFallBack.apply(id);
            if (r == null) {
                // 数据库不存在也要写空值缓存，防止恶意请求反复穿透到数据库。
                stringRedisTemplate.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
                return null;
            }
            // 数据库存在，写入逻辑过期缓存；后续热点请求即使过期也能先返回旧值。
            this.setObject2RedisWithLogicalExpire(key, r, ttl, timeUnit);
            return r;
        } catch (InterruptedException e) {
            // 恢复中断标记，避免吞掉线程中断信号。
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } finally {
            if (isLock) {
                // 只有当前线程真正拿到锁时才释放，避免误删其他线程的锁。
                unLock(lockKey);
            }
        }
    }

    /**
     * 逻辑过期解决缓存击穿
     * */
    public <R,ID> R queryByIdWithLogicalExpire(String keyPreFix,ID id,Class<R> type,Long ttl, TimeUnit timeUnit,
                                               Function<ID,R> dbFallBack){
        String key = keyPreFix + id;
        //1.从redis查询商铺
        String json = stringRedisTemplate.opsForValue().get(key);
        //2.redis判断是否存在
        if(StrUtil.isBlank(json)){
            //3.redis中不存在，直接返回
            return null;
        }
        //4.redis存在，将json转为RedisData对象
        RedisData redisData = JSONUtil.toBean(json,RedisData.class);
        R r1 = JSONUtil.toBean((JSONObject) redisData.getData(),type);
        LocalDateTime expireTime = redisData.getExpireTime();
        //5.判断是否过期
        if(expireTime.isAfter(LocalDateTime.now())){
            //5.1未过期，直接返回
            return r1;
        }
        //5.2已过期，缓存重建
        //5.2.1获取互斥锁
        boolean flag = tryLock(LOCK_SHOP_KEY+id);
        //5.2.2判断是否获取成功
        if(flag){
            //5.2.3成功，开启独立线程，实现缓存重建
            CACHE_REBUILD_EXECUTOR.submit(() -> {
                try {
                    R r2 = dbFallBack.apply(id);
                    this.setObject2RedisWithLogicalExpire(keyPreFix,r2,ttl,timeUnit);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    unLock(LOCK_SHOP_KEY+id);
                }
            });
        }
        //5.2.4返回过期的商铺信息
        return r1;
    }

    /**
     * 互斥锁上锁
     * */
    private boolean tryLock(String key){
        Boolean flag = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", 10, TimeUnit.SECONDS);
        return BooleanUtil.isTrue(flag);
    }
    /**
     * 互斥锁拆锁
     * */
    private void  unLock(String key){
        stringRedisTemplate.delete(key);
    }


}

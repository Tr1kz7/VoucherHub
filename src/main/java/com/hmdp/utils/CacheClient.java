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

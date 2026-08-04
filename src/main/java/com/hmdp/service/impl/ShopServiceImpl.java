package com.hmdp.service.impl;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.constant.SystemConstants;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.RedisData;
import org.springframework.cache.CacheManager;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.hmdp.constant.RedisConstants.*;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private CacheClient cacheClient;

    /**
    * 根据id查询商铺
     * */
    @Override
    public Result queryById(Long id) {
        //缓存穿透
        //Shop shop = queryByIdWithPassThrough(id);
        //Shop shop = cacheClient.queryByIdWithPassThrough(CACHE_SHOP_KEY,id,Shop.class,CACHE_SHOP_TTL,TimeUnit.MINUTES,id2 ->getById(id2));

        //互斥锁方案解决缓存击穿
        //Shop shop = queryByIdWithMutex(id);

        //逻辑过期方案解决缓存击穿
        //Shop shop = queryByIdWithLogicalExpire(id);
        Shop shop = cacheClient.queryByIdWithLogicalExpire(CACHE_SHOP_KEY,id,Shop.class,CACHE_SHOP_TTL,TimeUnit.MINUTES,this::getById);

        if (shop == null) {
            return Result.fail("店铺不存在");
        }
        return Result.ok(shop);
    }


    /**
     * 解决缓存穿透
     * */
    /*public Shop queryByIdWithPassThrough(Long id){
        String key = CACHE_SHOP_KEY + id;
        //1.从redis查询商铺
        String shopJson = stringRedisTemplate.opsForValue().get(key);
        //2.redis判断是否存在
        if(StrUtil.isNotBlank(shopJson)){
            //3.redis中存在，直接返回
            return JSONUtil.toBean(shopJson, Shop.class);
        }
        //4.命中是否为空值
        if(shopJson != null){
            return null;
        }
        //5.redis中没有，从数据库查询
        Shop shop = getById(id);
        //6.数据库不存在，直接返回错误信息
        if(shop == null){
            //7.将空值写入redis
            stringRedisTemplate.opsForValue().set(key, "",CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }
        //8.数据存在，存入redis
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(shop),CACHE_SHOP_TTL, TimeUnit.MINUTES);
        //9.返回结果
        return shop;
    }*/

    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);
    /**
     * 逻辑过期解决缓存击穿
     * */
    /*public Shop queryByIdWithLogicalExpire(Long id){
        String key = CACHE_SHOP_KEY + id;
        //1.从redis查询商铺
        String shopJson = stringRedisTemplate.opsForValue().get(key);
        //2.redis判断是否存在
        if(StrUtil.isBlank(shopJson)){
            //3.redis中不存在，直接返回
            return null;
        }
        //4.redis存在，将json转为RedisData对象
        RedisData redisData = JSONUtil.toBean(shopJson,RedisData.class);
        Shop shop = JSONUtil.toBean((JSONObject) redisData.getData(),Shop.class);
        LocalDateTime expireTime = redisData.getExpireTime();
        //5.判断是否过期
        if(expireTime.isAfter(LocalDateTime.now())){
            //5.1未过期，直接返回
            return shop;
        }
        //5.2已过期，缓存重建
        //5.2.1获取互斥锁
        boolean flag = tryLock(LOCK_SHOP_KEY+id);
        //5.2.2判断是否获取成功
        if(flag){
            //5.2.3成功，开启独立线程，实现缓存重建
            CACHE_REBUILD_EXECUTOR.submit(() -> {
                try {
                    this.saveShop2Redis(id , 1800L);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    unLock(LOCK_SHOP_KEY+id);
                }
            });
        }
        //5.2.4返回过期的商铺信息
        return shop;
    }*/

    /**
     * 互斥锁解决缓存击穿
     * */
    /*public Shop queryByIdWithMutex(Long id){
        String key = CACHE_SHOP_KEY + id;
        //1.从redis查询商铺
        String shopJson = stringRedisTemplate.opsForValue().get(key);
        //2.redis判断是否存在
        if(StrUtil.isNotBlank(shopJson)){
            //3.redis中存在，直接返回
            return JSONUtil.toBean(shopJson, Shop.class);
        }
        //4.命中是否为空值
        if(shopJson != null){
            return null;
        }
        //5.redis中没有数据
        Shop shop = null;
        String lockKey = LOCK_SHOP_KEY + id;
        try {
            //5.1获取互斥锁
            boolean isLock = tryLock(lockKey);
            //5.2判断互斥锁是否获取成功
            if(!isLock){
                //5.3获取失败，休眠后重试
                Thread.sleep(50);  //毫秒
                return queryByIdWithMutex(id);
            }
            //5.4获取成功，从数据库查询
            shop = getById(id);
            //6.数据库不存在，直接返回错误信息
            if(shop == null){
                //7.将空值写入redis
                stringRedisTemplate.opsForValue().set(key, "",CACHE_NULL_TTL, TimeUnit.MINUTES);
                return null;
            }
            //8.数据存在，存入redis
            stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(shop),CACHE_SHOP_TTL, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        } finally {
            //9.释放互斥锁
            unLock(lockKey);
        }
        //10.返回结果
        return shop;
    }*/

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

    /**
     * 缓存预加载
     * */
    public void saveShop2Redis(Long id,Long expireTimeGrowthWithSeconds){
        //1.查询店铺数据
        Shop shop = getById(id);
        //2.封装店铺数据和逻辑过期时间
        RedisData  redisData = new RedisData();
        redisData.setData(shop);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(expireTimeGrowthWithSeconds));
        //3.写入redis
        stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id,JSONUtil.toJsonStr(redisData));
    }


    /**
     * 根据id更新商铺信息
     * */
    @Override
    @Transactional
    public Result updateShopById(Shop shop) {
        Long id = shop.getId();
        if(id == null){
            return Result.fail("商铺id不能为null");
        }
        //1.操作数据库
        updateById(shop);
        //2.删除缓存
        stringRedisTemplate.delete(CACHE_SHOP_KEY+id );
        return Result.ok();
    }

    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        //判断x和y是否传递
        if(x == null ||  y == null){
            Page<Shop> page = query().eq("type_id", typeId)
                    .page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
            return Result.ok(page);
        }
        //计算分页参数
        int from = (current-1)*SystemConstants.DEFAULT_PAGE_SIZE;
        int end = current*SystemConstants.DEFAULT_PAGE_SIZE;
        //redis查询距离
        String key = SHOP_GEO_KEY+typeId;
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = stringRedisTemplate.opsForGeo()
                .search(key,
                        GeoReference.fromCoordinate(x, y),
                        new Distance(5000),
                        RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().limit(end)
                );
        if(results == null){
            return Result.ok();
        }
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> content = results.getContent();
        if(content.size() <= from){
            return Result.ok(Collections.emptyList());
        }
        List<Long> ids = new ArrayList(content.size());
        Map<String,Distance> distanceMap = new HashMap(content.size());
        content.stream().skip(from).forEach(result -> {
            String shopIdStr = result.getContent().getName();
            ids.add(Long.valueOf(shopIdStr));
            Distance distance = result.getDistance();
            distanceMap.put(shopIdStr, distance);
        });
        String idStr = StrUtil.join(",",ids);
        List<Shop> shops = query().in("id", ids).last("ORDER BY FIELD(id," + idStr + ")").list();
        for (Shop shop1 : shops) {
            shop1.setDistance(distanceMap.get(shop1.getId().toString()).getValue());
        }
        return Result.ok(shops);

    }
}

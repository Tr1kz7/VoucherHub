package com.hmdp.constant;

/**
 * redis参数的常量
 * */
public class RedisConstants {
    public static final String LOGIN_CODE_KEY = "login:code:"; //验证码前缀
    public static final Long LOGIN_CODE_TTL = 2L; //验证码有效期 minutes
    public static final String LOGIN_USER_KEY = "login:token:"; //登录token凭证前缀
    public static final Long LOGIN_USER_TTL = 180L;  //登录token有效期 minutes

    public static final Long CACHE_NULL_TTL = 2L; //缓存空对象的有效期

    public static final Long CACHE_SHOP_TTL = 30L; //店铺redis缓存有效期
    public static final String CACHE_SHOP_KEY = "cache:shop:"; //店铺redis缓存前缀

    public static final String CACHE_SHOPTYPE_KEY = "cache:shopType:"; //分类店铺redis缓存前缀

    public static final String LOCK_SHOP_KEY = "lock:shop:";  //redis互斥锁前缀
    public static final Long LOCK_SHOP_TTL = 10L;

    public static final String SECKILL_RECOVERY = "seckill:recovery";
    public static final String SECKILL_FAILURE = "seckill:failure:";
    public static final String SECKILL_STOCK_KEY = "seckill:stock:"; //保存秒杀优惠券到Redis
    public static final String SECKILL_OWNER_KEY = "seckill:owner:"; // 用户当前抢领的订单号
    public static final String SECKILL_ORDER_KEY = "seckill:order:"; //记录用户已经抢领过的优惠券，防止同一用户重复下单
    public static final String SECKILL_RESERVED_ORDERS_KEY = "seckill:reserved:orders"; //记录 Redis 已预扣但数据库还未确认的订单，用于宕机后的补偿扫描
    public static final String BLOG_LIKED_KEY = "blog:liked:"; //已经点赞的用户
    public static final String FEED_KEY = "feed:";
    public static final String SHOP_GEO_KEY = "shop:geo:";
    public static final String USER_SIGN_KEY = "sign:";
}

package com.hmdp.utils;

import lombok.Data;

import java.time.LocalDateTime;
/**
 * 逻辑过期解决缓存击穿
 * 封装实体类和逻辑过期时间
 **/
@Data
public class RedisData {
    private LocalDateTime expireTime; //逻辑过期时间
    private Object data;
}

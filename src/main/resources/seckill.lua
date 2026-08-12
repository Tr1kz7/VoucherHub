-- 优惠券 id
local voucherId = ARGV[1]
-- 用户 id
local userId = ARGV[2]

-- Redis 存储 key
local stockKey = "seckill:stock:" .. voucherId
local orderKey = "seckill:order:" .. voucherId

-- 先判断 Redis 中的秒杀库存，库存不足直接拒绝，不再发送 RocketMQ 消息。
if (tonumber(redis.call("get", stockKey)) <= 0) then
    -- 库存不足
    return 1
end

-- 再判断当前用户是否已经购买过该券，保证 Redis 层先挡住重复请求。
if (redis.call("sismember", orderKey, userId) == 1) then
    -- 重复下单
    return 2
end

-- 预扣 Redis 库存并记录用户购买标记，订单落库交给 RocketMQ 消费者处理。
redis.call("incrby", stockKey, -1)
redis.call("sadd", orderKey, userId)
return 0

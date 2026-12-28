-- 优惠券 id
local voucherId = ARGV[1]
-- 用户 id
local userId = ARGV[2]
-- 订单 id
local orderId = ARGV[3]
-- 预扣时间戳，Java 传入当前毫秒时间，扫描器用它判断订单是否超时未确认
local reserveTime = ARGV[4]

-- Redis 存储 key
local stockKey = "seckill:stock:" .. voucherId
local orderKey = "seckill:order:" .. voucherId
local reservedOrdersKey = "seckill:reserved:orders"

-- 先判断 Redis 中的秒杀库存，库存不足直接拒绝，不再发送 RocketMQ 消息。
if (tonumber(redis.call("get", stockKey)) <= 0) then
    -- 库存不足
    return 1
end

-- 再判断当前用户是否已经领取过该券，保证 Redis 层先挡住重复请求。
if (redis.call("sismember", orderKey, userId) == 1) then
    -- 重复下单
    return 2
end

-- 预扣 Redis 库存并记录用户领取标记，订单落库交给 RocketMQ 消费者处理。
redis.call("incrby", stockKey, -1)
redis.call("sadd", orderKey, userId)
-- 退券补偿只能释放自己这一次领取，不能释放重新抢到的新券。
redis.call("hset", "seckill:owner:" .. voucherId, userId, orderId)
-- 额外记录“已预扣但未确认”的订单。正常消费成功会删除它；宕机或死信时扫描器靠它补单或回滚库存。
redis.call("zadd", reservedOrdersKey, reserveTime, orderId .. ":" .. userId .. ":" .. voucherId)
return 0

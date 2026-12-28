-- 优惠券 id
local voucherId = ARGV[1]
-- 用户 id
local userId = ARGV[2]
-- 预扣记录成员，格式为 orderId:userId:voucherId
local reservedMember = ARGV[3]

-- Redis 存储 key
local stockKey = "seckill:stock:" .. voucherId
local orderKey = "seckill:order:" .. voucherId
local reservedOrdersKey = "seckill:reserved:orders"

-- 先删除预扣凭证，只有抢到删除权的一方才能回滚库存，避免死信消费和定时扫描重复加库存。
if (redis.call("zrem", reservedOrdersKey, reservedMember) == 0) then
    return 0
end

-- 迟到的补偿只能清理自己的预扣凭证，不能撤销新订单。旧版本预扣可能没有 owner。
local owner = redis.call("hget", "seckill:owner:" .. voucherId, userId)
if owner and owner ~= string.match(reservedMember, "^[^:]+") then
    return 0
end
redis.call("incrby", stockKey, 1)
redis.call("srem", orderKey, userId)
redis.call("hdel", "seckill:owner:" .. voucherId, userId)
return 1

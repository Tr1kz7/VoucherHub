-- 失败订单只能撤销自己的预扣。真实可用库存由校准任务从数据库恢复，绝不盲目 INCR。
local voucher, user, member, reason = unpack(ARGV)
local order = string.match(member, '^[^:]+')
local reserved = 'seckill:reserved:orders'
local owners = 'seckill:owner:' .. voucher
if not redis.call('zscore', reserved, member) then return 0 end
local owner = redis.call('hget', owners, user)
if owner and owner ~= order then
    redis.call('zrem', reserved, member)
    return 0
end
redis.call('hset', 'seckill:recovery', voucher, 'RECONCILING')
redis.call('set', 'seckill:failure:' .. user .. ':' .. order, reason, 'EX', 3600)
redis.call('srem', 'seckill:order:' .. voucher, user)
redis.call('hdel', owners, user)
redis.call('zrem', reserved, member)
return 1

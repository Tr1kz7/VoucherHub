-- 旧订单没有 owner，首次退券仍以一人一单标记为准。
local owner = redis.call('hget', KEYS[3], ARGV[1])
if owner and owner ~= ARGV[2] then return 0 end
if redis.call('sismember', KEYS[2], ARGV[1]) == 0 then return 0 end
if redis.call('exists', KEYS[1]) == 0 then return -1 end
redis.call('incr', KEYS[1])
redis.call('srem', KEYS[2], ARGV[1])
redis.call('hdel', KEYS[3], ARGV[1])
redis.call('zrem', KEYS[4], ARGV[2] .. ':' .. ARGV[1] .. ':' .. ARGV[3])
return 1

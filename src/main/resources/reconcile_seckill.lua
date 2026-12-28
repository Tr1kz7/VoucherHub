-- 分批准备快照。未完成的快照自动过期，不影响正在使用的领取标记。
local members = KEYS[1] .. ':members'
local mapping = KEYS[1] .. ':owners'
if ARGV[1] == 'STAGE' then
    for i = 2, #ARGV, 2 do
        redis.call('sadd', members, ARGV[i])
        redis.call('hset', mapping, ARGV[i], ARGV[i + 1])
    end
    redis.call('expire', members, 120)
    redis.call('expire', mapping, 120)
    return 1
end

local voucher, stock, count = ARGV[2], ARGV[3], tonumber(ARGV[4])
local recovery = 'seckill:recovery'
if redis.call('hget', recovery, voucher) ~= 'RECONCILING' then return 0 end
if redis.call('scard', members) ~= count or redis.call('hlen', mapping) ~= count then return 0 end
local claimed = 'seckill:order:' .. voucher
local owners = 'seckill:owner:' .. voucher
redis.call('unlink', claimed, owners)
if count > 0 then
    redis.call('rename', members, claimed)
    redis.call('rename', mapping, owners)
    redis.call('persist', claimed)
    redis.call('persist', owners)
end
redis.call('set', 'seckill:stock:' .. voucher, stock)
if redis.call('xlen', 'seckill:waiting:' .. voucher) > 0 then
    redis.call('hset', recovery, voucher, 'DRAINING')
else
    redis.call('hdel', recovery, voucher)
end
return 1

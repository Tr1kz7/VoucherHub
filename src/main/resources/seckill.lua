-- 所有订单号都按字符串传递，避免 Lua 数值精度损失。
local voucher, op, user, order, now = unpack(ARGV)
local stockKey = 'seckill:stock:' .. voucher
local claimed = 'seckill:order:' .. voucher
local owners = 'seckill:owner:' .. voucher
local reserved = 'seckill:reserved:orders'
local recovery = 'seckill:recovery'
local queue = 'seckill:waiting:' .. voucher
local tickets = 'seckill:tickets:' .. voucher
local state = redis.call('hget', recovery, voucher)
if op == 'HEAD' then
    if state ~= 'DRAINING' then return nil end
    local entry = redis.call('xrange', queue, '-', '+', 'COUNT', 1)[1]
    if not entry then
        redis.call('hdel', recovery, voucher)
        return nil
    end
    return entry[2][2] .. ':' .. entry[2][4]
end
local raw = redis.call('get', stockKey)
local stock = tonumber(raw)
local draining = op == 'DRAIN' or op == 'DRAIN_CHECK' or op == 'CLOSE'
local head

-- 只允许当前队首出队。发送半消息失败时不弹出，后续实例仍能重试。
if draining then
    if state ~= 'DRAINING' then return 'RETRY' end
    head = redis.call('xrange', queue, '-', '+', 'COUNT', 1)[1]
    if not head or head[2][2] ~= order or head[2][4] ~= user then return 'RETRY' end
end

local function finish(result)
    if draining then
        if result ~= 'RESERVED' then
            redis.call('set', 'seckill:failure:' .. user .. ':' .. order, result, 'EX', 3600)
        end
        redis.call('xdel', queue, head[1])
        redis.call('hdel', tickets, user)
        -- 最后一条出队与恢复正常预扣不可分割，避免新请求插队或滞留。
        if redis.call('xlen', queue) == 0 then
            redis.call('del', queue)
            redis.call('hdel', recovery, voucher)
        end
    end
    return result
end

if op == 'CLOSE' then return finish('CLOSED') end
-- Redis DECR 要求规范的十进制整数，损坏的库存也进入校准。
if not stock or stock < 0 or stock > 2147483647 or stock ~= math.floor(stock) or tostring(stock) ~= raw then
    redis.call('hset', recovery, voucher, 'RECONCILING')
    state = 'RECONCILING'
    if draining then return 'RETRY' end
end

if not draining then
    local ticket = redis.call('hget', tickets, user)
    if ticket then return 'TICKET:' .. ticket end
    local owner = redis.call('hget', owners, user)
    if owner and redis.call('zscore', reserved, owner .. ':' .. user .. ':' .. voucher) then
        return 'TICKET:' .. owner
    end
    if state then
        redis.call('xadd', queue, '*', 'order', order, 'user', user)
        redis.call('hset', tickets, user, order)
        return 'TICKET:' .. order
    end
    if op ~= 'CHECK' and op ~= 'RESERVE' then return 'RETRY' end
end

if redis.call('sismember', claimed, user) == 1 then return finish('DUPLICATE') end
if stock <= 0 then return finish('SOLD_OUT') end
-- 对已经没有资格的队首直接给出最终结果，避免为每个售罄请求发送半消息。
if op == 'CHECK' or op == 'DRAIN_CHECK' then return 'PASS' end
redis.call('decr', stockKey)
redis.call('sadd', claimed, user)
redis.call('hset', owners, user, order)
redis.call('zadd', reserved, now, order .. ':' .. user .. ':' .. voucher)
return finish('RESERVED')

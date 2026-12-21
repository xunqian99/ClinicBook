-- One Redis instance. KEYS: ready, free, patient guard, slot owners, request, recovery index
-- ARGV: requestId, account:patient:period:shift, opens, closes
if redis.call('exists', KEYS[5]) == 1 then return -5 end
local expected = tonumber(redis.call('get', KEYS[1]))
if not expected then return -4 end
if redis.call('scard', KEYS[2]) ~= expected then
    redis.call('del', KEYS[1])
    return -4
end
local time = redis.call('time')
local now = tonumber(time[1])*1000 + math.floor(tonumber(time[2])/1000)
if now < tonumber(ARGV[3]) or now >= tonumber(ARGV[4]) then return -2 end
if redis.call('exists', KEYS[3]) == 1 then return -3 end
local slot = redis.call('spop', KEYS[2])
if not slot then return -1 end
redis.call('decr', KEYS[1])
redis.call('set', KEYS[3], ARGV[1])
redis.call('hset', KEYS[4], slot, ARGV[1])
redis.call('set', KEYS[5], ARGV[2]..':'..slot)
redis.call('zadd', KEYS[6], now, ARGV[1])
return tonumber(slot)

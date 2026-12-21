-- The marker and the count must belong to the same inventory snapshot.
local expected = tonumber(redis.call('get',KEYS[1]))
if not expected then return -1 end
if redis.call('scard',KEYS[2]) ~= expected then
    redis.call('del',KEYS[1])
    return -1
end
return expected

-- Inventory is read under the period row lock. Preserve in-flight Redis reservations.
redis.call('del',KEYS[2])
local ttl = tonumber(ARGV[1])
for i=2,#ARGV do
    local id = ARGV[i]
    if redis.call('hexists',KEYS[3],id)==0 then redis.call('sadd',KEYS[2],id) end
end
-- Count 0 is a valid full period. An absent set with a positive count needs repair.
redis.call('set',KEYS[1],redis.call('scard',KEYS[2]),'EX',ttl)
redis.call('expire',KEYS[2],ttl+10)
return 1

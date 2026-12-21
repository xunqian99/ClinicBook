-- Inventory is read under the period row lock. Preserve in-flight Redis reservations.
redis.call('del',KEYS[2])
for _,id in ipairs(ARGV) do
    if redis.call('hexists',KEYS[3],id)==0 then redis.call('sadd',KEYS[2],id) end
end
redis.call('set',KEYS[1],'1','EX',600)
redis.call('expire',KEYS[2],610)
return 1

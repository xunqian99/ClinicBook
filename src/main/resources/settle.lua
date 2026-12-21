-- Only the original reservation may release the slot and its associated guard.
if redis.call('hget', KEYS[4], ARGV[2]) ~= ARGV[1] then return 0 end
redis.call('hdel', KEYS[4], ARGV[2])
if redis.call('get', KEYS[3]) == ARGV[1] then redis.call('del', KEYS[3]) end
if ARGV[3] == 'true' and redis.call('exists',KEYS[1]) == 1 then
    redis.call('sadd',KEYS[2],ARGV[2])
end
redis.call('del', KEYS[5])
redis.call('zrem', KEYS[6], ARGV[1])
return 1

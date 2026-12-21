package com.clinicbook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import static com.clinicbook.Domain.*;

/** Shared Redis snapshots. Inventory and pending reservations are never stored here. */
final class ReadCache {
    private static final String VERSION="cb:schedule:version";
    private static final DefaultRedisScript<Long> INVALIDATE=new DefaultRedisScript<>("""
        redis.call('incr',KEYS[1])
        return redis.call('del',unpack(KEYS,2))
        """,Long.class);
    private static final DefaultRedisScript<Long> STORE=new DefaultRedisScript<>("""
        if (redis.call('get',KEYS[1]) or '') ~= ARGV[1] then return 0 end
        for i=2,#KEYS do
            redis.call('set',KEYS[i],ARGV[2*i-2],'EX',ARGV[2*i-1],'NX')
        end
        return 1
        """,Long.class);

    private final StringRedisTemplate redis;
    private final RedissonClient locks;
    private final ObjectMapper json;
    // Bound cache traffic separately from the 24-connection pool used by all operations.
    static final int MAX_LOADS=6;
    private final Semaphore permits=new Semaphore(MAX_LOADS,true);
    private final AtomicInteger active=new AtomicInteger();
    private final ConcurrentMap<String,CountDownLatch> loading=new ConcurrentHashMap<>();
    final AtomicInteger peak=new AtomicInteger();
    final AtomicLong rejected=new AtomicLong();
    final AtomicLong coalesced=new AtomicLong();

    ReadCache(StringRedisTemplate redis,RedissonClient locks,ObjectMapper json){
        this.redis=redis;this.locks=locks;this.json=json;
    }
    <T> T limited(Supplier<T> load){
        try{
            if(!permits.tryAcquire(250,TimeUnit.MILLISECONDS)){
                rejected.incrementAndGet();
                throw new Failure(503,"UNAVAILABLE");
            }
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new Failure(503,"RETRY");
        }
        peak.accumulateAndGet(active.incrementAndGet(),Math::max);
        try{return load.get();}
        finally{active.decrementAndGet();permits.release();}
    }
    <T> T locked(String name,Supplier<T> lookup,Supplier<T> action){
        // Local waiters only share a completion signal. They re-read Redis after invalidation or failure.
        var done=new CountDownLatch(1);
        var leader=loading.putIfAbsent(name,done);
        try{
            if(leader!=null){
                if(!leader.await(2,TimeUnit.SECONDS))throw new Failure(503,"RETRY");
                T hit=lookup.get();
                if(hit!=null){
                    coalesced.incrementAndGet();
                    return hit;
                }
            }
            var lock=locks.getLock(name+":lock");
            if(!lock.tryLock(2,TimeUnit.SECONDS))throw new Failure(503,"RETRY");
            try{
                T hit=lookup.get();
                return hit!=null?hit:action.get();
            }finally{lock.unlock();}
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new Failure(503,"RETRY");
        }finally{
            if(leader==null){
                loading.remove(name,done);
                done.countDown();
            }
        }
    }
    void invalidate(Collection<String> names){
        var keys=new ArrayList<String>();
        keys.add(VERSION);
        keys.addAll(names);
        redis.execute(INVALIDATE,keys);
    }
    <T> T get(String key,TypeReference<T> type,Supplier<T> load){
        String raw=redis.opsForValue().get(key);
        if(raw==null)raw=fill(key,key,()->Collections.singletonMap(key,limited(load)));
        return decode(key,raw,type);
    }
    <T> T decode(String key,String value,TypeReference<T> type){
        try{return json.readValue(value,type);}
        catch(JsonProcessingException e){
            redis.delete(key);
            throw new Failure(503,"CACHE_FORMAT");
        }
    }
    // Check again inside the lock. Only install the missing days if no edit committed during the read.
    String fill(String key,String group,Supplier<? extends Map<String,?>> load){
        var strings=redis.opsForValue();
        return locked(group,()->strings.get(key),()->{
            String version=strings.get(VERSION);
            Map<String,?> values=load.get();
            var keys=new ArrayList<String>();
            var args=new ArrayList<String>();
            keys.add(VERSION);
            args.add(Objects.toString(version,""));
            String result=null;
            for(var entry:values.entrySet()){
                Object value=entry.getValue();
                boolean empty=value==null || (value instanceof Collection<?> c && c.isEmpty());
                String raw;
                try{raw=json.writeValueAsString(value);}
                catch(JsonProcessingException e){throw new Failure(503,"CACHE_FORMAT");}
                keys.add(entry.getKey());
                args.add(raw);
                args.add(Integer.toString(empty?jitter(10,20):jitter(240,360)));
                if(key.equals(entry.getKey()))result=raw;
            }
            redis.execute(STORE,keys,args.toArray());
            return Objects.requireNonNull(result);
        });
    }
    static int jitter(int low,int high){
        return ThreadLocalRandom.current().nextInt(low,high+1);
    }
}

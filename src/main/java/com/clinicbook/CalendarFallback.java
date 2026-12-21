package com.clinicbook;

import org.springframework.data.redis.RedisConnectionFailureException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import static com.clinicbook.Domain.*;

/** Only the public calendar may fall back to MySQL. Never share live inventory across requests. */
final class CalendarFallback {
    record Range(long department,String first,String last){}
    record Result(List<Map<String,Object>> items,boolean degraded){}
    private final ConcurrentMap<Range,CompletableFuture<List<Map<String,Object>>>> pending=new ConcurrentHashMap<>();
    final AtomicLong degraded=new AtomicLong();
    private final AtomicLong retryAt=new AtomicLong();
    private static final long PROBING=Long.MAX_VALUE;

    Result read(Range range,Supplier<List<Map<String,Object>>> normal,Supplier<List<Map<String,Object>>> fallback){
        long until=retryAt.get();
        if(until!=0 && (System.nanoTime()<until || !retryAt.compareAndSet(until,PROBING)))
            return readOnly(range,fallback);
        try{
            return new Result(normal.get(),false);
        }catch(RuntimeException e){
            if(!redisOffline(e))throw e;
            retryAt.set(System.nanoTime()+TimeUnit.SECONDS.toNanos(1));
            return readOnly(range,fallback);
        }finally{
            if(until!=0)retryAt.compareAndSet(PROBING,0);
        }
    }
    private boolean redisOffline(Throwable error){
        for(Throwable e=error;e!=null;e=e.getCause()){
            if(e instanceof RedisConnectionFailureException || e instanceof io.lettuce.core.RedisCommandTimeoutException
                || e instanceof io.lettuce.core.RedisConnectionException
                || e instanceof org.redisson.client.RedisConnectionException
                || e instanceof org.redisson.client.RedisTimeoutException)return true;
        }
        return false;
    }
    private Result readOnly(Range range,Supplier<List<Map<String,Object>>> load){
        degraded.incrementAndGet();
        var future=new CompletableFuture<List<Map<String,Object>>>();
        var current=pending.putIfAbsent(range,future);
        if(current!=null){
            try{return new Result(current.get(2,TimeUnit.SECONDS),true);}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new Failure(503,"RETRY");}
            catch(ExecutionException|TimeoutException e){throw new Failure(503,"UNAVAILABLE");}
        }
        try{
            var rows=load.get();
            future.complete(rows);
            return new Result(rows,true);
        }catch(RuntimeException e){
            future.completeExceptionally(e);
            throw e;
        }finally{pending.remove(range,future);}
    }
}

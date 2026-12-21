package com.clinicbook;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

class ReadCacheTest {
    @Test void databaseLimitRejectsExcessWorkAndReleasesPermitsOnFailure() throws Exception {
        var cache=new ReadCache(null,null,null);
        var started=new CountDownLatch(ReadCache.MAX_LOADS);
        var gate=new CountDownLatch(1);
        var executor=Executors.newFixedThreadPool(ReadCache.MAX_LOADS);
        var tasks=new ArrayList<Future<?>>();
        try{
            for(int i=0;i<ReadCache.MAX_LOADS;i++)tasks.add(executor.submit(()->cache.limited(()->{
                started.countDown();
                try{gate.await(5,TimeUnit.SECONDS);}
                catch(InterruptedException e){throw new AssertionError(e);}
                return null;
            })));
            assertThat(started.await(3,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->cache.limited(()->1)).isInstanceOf(Domain.Failure.class).hasMessage("UNAVAILABLE");
            assertThat(cache.peak.get()).isEqualTo(ReadCache.MAX_LOADS);
            assertThat(cache.rejected.get()).isOne();
        }finally{gate.countDown();executor.shutdown();}
        for(var task:tasks)task.get(2,TimeUnit.SECONDS);
        for(int i=0;i<ReadCache.MAX_LOADS;i++)
            assertThatThrownBy(()->cache.limited(()->{throw new IllegalStateException();})).isInstanceOf(IllegalStateException.class);
        assertThat(cache.limited(()->1)).isOne();
    }

    @Test void sqlFailureNeverTriggersAnotherSqlReadAndRedisCooldownSkipsConnectionAttempts(){
        var fallback=new CalendarFallback();
        var range=new CalendarFallback.Range(1,"2026-12-21","2026-12-27");
        var sql=new DataAccessResourceFailureException("database");
        assertThatThrownBy(()->fallback.read(range,()->{throw sql;},List::of)).isSameAs(sql);
        assertThatThrownBy(()->fallback.read(range,()->{throw new RedisConnectionFailureException("offline");},
            ()->{throw sql;})).isSameAs(sql);
        assertThat(fallback.read(range,()->{throw new AssertionError();},List::of).degraded()).isTrue();
    }
}

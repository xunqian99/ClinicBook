package com.clinicbook;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.redisson.api.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import static com.clinicbook.Domain.*;

@Service
class HotData {
    final StringRedisTemplate redis;
    final TransactionTemplate tx;
    final RedissonClient redisson;
    final BookingMapper orders;
    final ScheduleMapper schedule;
    final ObjectMapper json;
    final AtomicLong reads=new AtomicLong();
    static DefaultRedisScript<Long> script(String name){
        DefaultRedisScript<Long> s=new DefaultRedisScript<>();s.setLocation(new ClassPathResource(name+".lua"));
        s.setResultType(Long.class);return s;
    }
    private static final DefaultRedisScript<Long> RESERVE=script("reserve"), SETTLE=script("settle"), REBUILD=script("rebuild");
    HotData(StringRedisTemplate r,TransactionTemplate t,RedissonClient lock,BookingMapper b,ScheduleMapper d,ObjectMapper j){
        redis=r;tx=t;redisson=lock;orders=b;schedule=d;json=j;
    }
    String calendarKey(long dept,String date){return "cb:calendar:"+dept+":"+date;}
    void invalidate(long dept,String date){
        String key=calendarKey(dept,date);
        redis.opsForValue().increment(key+":version");
        redis.delete(key);
    }
    <T> T cached(String key,TypeReference<T> type,Supplier<T> load){
        var strings=redis.opsForValue();
        try{
            String s=strings.get(key);
            if(s!=null)return json.readValue(s,type);
            RLock lock=redisson.getLock(key+":lock");
            lock.lock();
            try{
                s=strings.get(key);
                if(s!=null)return json.readValue(s,type);
                String version=strings.get(key+":version");
                T data=load.get();
                if(data!=null){
                    strings.set(key,json.writeValueAsString(data),Duration.ofSeconds(data instanceof List<?> l && l.isEmpty()?15:300));
                    if(!Objects.equals(version,strings.get(key+":version")))strings.getOperations().delete(key);
                }
                return data;
            }finally{lock.unlock();}
        }catch(com.fasterxml.jackson.core.JsonProcessingException e){
            redis.delete(key);throw new Failure(503,"CACHE_FORMAT");
        }
    }
    Period meta(long pid){
        return found(cached("cb:meta:"+pid,new TypeReference<Period>(){},()->schedule.period(pid)));
    }
    List<Map<String,Object>> calendar(long dept,String date,boolean bypass) {
        Supplier<List<Map<String,Object>>> source=()->{reads.incrementAndGet();return schedule.schedule(dept,date);};
        List<Map<String,Object>> rows=bypass?source.get():cached(calendarKey(dept,date),new TypeReference<>(){},source);
        long now=System.currentTimeMillis();
        for(var row:rows){
            long pid=Long.parseLong(row.get("periodId").toString());
            if(!"PUBLISHED".equals(row.get("state"))||now>=Long.parseLong(row.get("closes").toString())){
                row.put("available",0);continue;
            }
            if(!Boolean.TRUE.equals(redis.hasKey("cb:ready:"+pid))) rebuild(pid);
            row.put("available",redis.opsForSet().size("cb:free:"+pid));
        }
        return rows;
    }
    void rebuild(long pid) {
        tx.executeWithoutResult(st->{
            Period p=found(schedule.lock(pid));
            if(Boolean.TRUE.equals(redis.hasKey("cb:ready:"+pid)))return;
            var ids=p.state().equals("PUBLISHED")?schedule.available(pid):List.of();
            redis.execute(REBUILD,List.of("cb:ready:"+pid,"cb:free:"+pid,"cb:owners:"+pid),ids.toArray());
        });
    }
    void refresh(long pid) {
        redis.delete(List.of("cb:ready:"+pid,"cb:meta:"+pid));
    }
    List<String> keys(long pid,long shift,long patient,String r){
        return List.of("cb:ready:"+pid,"cb:free:"+pid,"cb:guard:"+shift+":"+patient,"cb:owners:"+pid,
            "cb:req:"+r,"cb:pending");
    }
    long reserve(Actor actor,Booking b,Period p){
        var keys=keys(p.id(),p.shiftId(),b.patient(),b.request());
        for(int i=0;i<2;i++){
            long slot=redis.execute(RESERVE,keys,b.request(),actor.id()+":"+b.patient()+":"+p.id()+":"+p.shiftId(),
                                    String.valueOf(p.opens()),String.valueOf(p.closes()));
            if(slot!=-4)return slot;
            rebuild(p.id());
        }
        throw new Failure(503,"RETRY");
    }
    void settle(Request r,long shift,boolean restore) {
        redis.execute(SETTLE,keys(r.periodId(),shift,r.patientId(),r.id()),r.id(),String.valueOf(r.slotId()),String.valueOf(restore));
    }
    void refreshQueue(long period){
        String key="cb:queue:"+period;
        tx.executeWithoutResult(st->{
            schedule.lock(period);
            var entries=orders.waiting(period);
            redis.delete(key);
            if(entries.isEmpty())return;
            Set<ZSetOperations.TypedTuple<String>> members=new HashSet<>();
            for(var e:entries)members.add(ZSetOperations.TypedTuple.of(e.id(),(double)e.seq()));
            redis.opsForZSet().add(key,members);
        });
    }
    long ahead(long period,String queue) {
        String key="cb:queue:"+period;
        Long rank=redis.opsForZSet().rank(key,queue);
        if(rank==null){refreshQueue(period);rank=redis.opsForZSet().rank(key,queue);}
        return rank==null?0:rank;
    }
}

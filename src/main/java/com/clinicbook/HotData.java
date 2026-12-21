package com.clinicbook;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.redisson.api.*;
import org.springframework.context.annotation.Lazy;
import java.time.LocalDate;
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
    HotData(StringRedisTemplate r,TransactionTemplate t,@Lazy RedissonClient lock,BookingMapper b,ScheduleMapper d,ObjectMapper j){
        redis=r;tx=t;redisson=lock;orders=b;schedule=d;json=j;
        cache=new ReadCache(r,lock,j);
    }
    private final ReadCache cache;
    private final CalendarFallback fallback=new CalendarFallback();
    private final AtomicLong indexReads=new AtomicLong(),periodReads=new AtomicLong(),rebuilds=new AtomicLong();
    static final String DEPARTMENTS="cb:departments", PERIOD_LIMIT="cb:period-limit";
    private static final TypeReference<List<Map<String,Object>>> ROWS=new TypeReference<>(){};
    private static final TypeReference<Period> PERIOD=new TypeReference<>(){};
    private static final DefaultRedisScript<Long> AVAILABLE=script("available");

    Map<String,Number> stats(){
        return Map.of("indexQueries",indexReads.get(),"periodQueries",periodReads.get(),
            "inventoryRebuilds",rebuilds.get(),"degradedRequests",fallback.degraded.get(),
            "coalescedLoads",cache.coalesced.get(),
            "maxLoads",ReadCache.MAX_LOADS,"peakLoads",cache.peak.get(),"rejectedLoads",cache.rejected.get());
    }
    String calendarKey(long dept,String date){return "cb:calendar:"+dept+":"+date;}
    void invalidate(Collection<String> keys){cache.invalidate(keys);}
    void invalidate(ShiftSnapshot shift){
        long dept=shift.department();
        var keys=new ArrayList<>(List.of(calendarKey(dept,shift.day()),"cb:days:"+dept,PERIOD_LIMIT));
        for(Period p:shift.periods()){
            keys.add("cb:meta:"+p.id());
            keys.add("cb:ready:"+p.id());
        }
        cache.invalidate(keys);
    }
    private <T> T index(String key,TypeReference<T> type,Supplier<T> query){
        return cache.get(key,type,()->{indexReads.incrementAndGet();return query.get();});
    }
    Period meta(long pid){
        if(pid<=0)throw new Failure(404,"NOT_FOUND");
        String key="cb:meta:"+pid;
        String raw=redis.opsForValue().get(key);
        if(raw!=null)return found(cache.decode(key,raw,PERIOD));
        long ceiling=index(PERIOD_LIMIT,new TypeReference<Long>(){},schedule::lastPeriod);
        if(pid>ceiling)throw new Failure(404,"NOT_FOUND");
        return found(cache.get(key,PERIOD,()->{periodReads.incrementAndGet();return schedule.period(pid);}));
    }
    private List<Map<String,Object>> query(long dept,String first,String last){
        return cache.limited(()->{
            reads.incrementAndGet();
            return schedule.schedule(dept,first,last);
        });
    }
    private Set<String> days(long dept){
        var departments=index(DEPARTMENTS,new TypeReference<Set<Long>>(){},schedule::departmentIds);
        if(!departments.contains(dept))return Set.of();
        return index("cb:days:"+dept,new TypeReference<Set<String>>(){},()->schedule.days(dept));
    }
    private Map<String,List<Map<String,Object>>> week(long dept,LocalDate monday,String requested){
        String start=monday.getYear()<1000?"1000-01-01":monday.toString();
        LocalDate sunday=monday.plusDays(6);
        String end=sunday.getYear()>9999?"9999-12-31":sunday.toString();
        var values=new HashMap<String,List<Map<String,Object>>>();
        for(var row:query(dept,start,end)){
            var key=calendarKey(dept,row.remove("dayKey").toString());
            values.computeIfAbsent(key,k->new ArrayList<>()).add(row);
        }
        values.putIfAbsent(requested,List.of());
        return values;
    }
    private List<Map<String,Object>> snapshots(long dept,LocalDate first,int count,boolean bypass){
        var rows=new ArrayList<Map<String,Object>>();
        Set<String> visible=null;
        for(int i=0;i<count;i++){
            var day=first.plusDays(i);
            String date=day.toString();
            if(bypass){
                var direct=query(dept,date,date);
                direct.forEach(r->r.remove("dayKey"));
                rows.addAll(direct);
                continue;
            }
            String key=calendarKey(dept,date);
            String raw=redis.opsForValue().get(key);
            if(raw==null){
                if(visible==null)visible=days(dept);
                if(!visible.contains(date))continue;
                LocalDate monday=day.minusDays(day.getDayOfWeek().getValue()-1);
                raw=cache.fill(key,"cb:week:"+dept+":"+monday,()->week(dept,monday,key));
            }
            rows.addAll(cache.decode(key,raw,ROWS));
        }
        return rows;
    }
    CalendarFallback.Result calendar(long dept,LocalDate first,int count,boolean bypass){
        var range=new CalendarFallback.Range(dept,first.toString(),first.plusDays(count-1).toString());
        return fallback.read(range,()->{
            var rows=snapshots(dept,first,count,bypass);
            availability(rows,false);
            return rows;
        },()->{
            // Re-read the whole window. Never return a mixture of live and guessed counts.
            var rows=query(dept,range.first(),range.last());
            rows.forEach(row->row.remove("dayKey"));
            availability(rows,true);
            return rows;
        });
    }
    private void availability(List<Map<String,Object>> rows,boolean readOnly){
        long now=System.currentTimeMillis();
        for(var row:rows){
            long pid=((Number)row.get("periodId")).longValue();
            if(!"PUBLISHED".equals(row.get("state"))||now>=((Number)row.get("closes")).longValue())
                row.put("available",0);
            else if(readOnly)row.put("available",-1);
            else row.put("available",available(pid));
        }
    }
    private long available(long pid){
        var keys=List.of("cb:ready:"+pid,"cb:free:"+pid);
        for(int i=0;i<2;i++){
            long count=redis.execute(AVAILABLE,keys);
            if(count>=0)return count;
            rebuild(pid);
        }
        throw new Failure(503,"RETRY");
    }
    void rebuild(long pid){
        String marker="cb:ready:"+pid;
        cache.locked(marker,()->Boolean.TRUE.equals(redis.hasKey(marker))?1L:null,
            ()->cache.limited(()->tx.execute(st->{
                Period p=found(schedule.lock(pid));
                if(Boolean.TRUE.equals(redis.hasKey(marker)))return null;
                var args=new ArrayList<String>();
                args.add(Integer.toString(ReadCache.jitter(540,660)));
                if(p.state().equals("PUBLISHED"))args.addAll(schedule.available(pid));
                rebuilds.incrementAndGet();
                return redis.execute(REBUILD,List.of(marker,"cb:free:"+pid,"cb:owners:"+pid),args.toArray());
            })));
    }
    void refresh(long pid){
        cache.invalidate(List.of("cb:ready:"+pid,"cb:meta:"+pid));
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

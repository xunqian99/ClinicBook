package com.clinicbook;

import org.springframework.web.bind.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import java.util.*;
import org.slf4j.*;
import static com.clinicbook.Domain.*;

@RestController
@RequestMapping("/api/bookings")
class BookingApi {
    private static final Logger log=LoggerFactory.getLogger(BookingApi.class);
    final BookingMapper orders;
    final ScheduleMapper db;
    final HotData hot;
    final Sessions sessions;
    final TransactionTemplate tx;
    @Value("${clinic.bench}") boolean bench;
    BookingApi(BookingMapper o,ScheduleMapper d,HotData h,Sessions s,TransactionTemplate t){
        orders=o;db=d;hot=h;sessions=s;tx=t;
    }
    @GetMapping("/requests/{id}") Object status(@RequestAttribute Actor actor,@PathVariable String id) {
        var r=orders.request(id);
        if(r==null){
            String data=found(hot.redis.opsForValue().get("cb:req:"+id));
            permit(data.startsWith(actor.id()+":"));
            sessions.access(actor,Long.parseLong(data.split(":")[1]));
            return new Receipt(id,"PENDING");
        }
        permit(actor.id()==r.accountId());
        sessions.access(actor,r.patientId());
        return receipt(r);
    }
    Receipt receipt(Request r){
        if("SUCCESS".equals(r.state())){
            Visit v=found(orders.bySource("R:"+r.id()));
            return new Receipt(v.id(),v.state());
        }
        return new Receipt(r.id(),r.state());
    }
    void same(Request r,Actor a,Booking b){
        check(r.accountId()==a.id() && r.patientId()==b.patient() && r.periodId()==b.period(),"REQUEST_CONFLICT");
    }
    @PostMapping
    Receipt book(@RequestAttribute Actor actor,@RequestBody Booking b,@RequestParam(defaultValue="false") boolean baseline){
        require(b.request()!=null&&b.request().matches("[a-zA-Z0-9_-]{8,48}"),"INVALID_REQUEST");
        permit(!baseline||bench);
        sessions.access(actor,b.patient());
        Request prior=orders.request(b.request());
        if(prior!=null){same(prior,actor,b);return receipt(prior);}
        var p=hot.meta(b.period());
        check("PUBLISHED".equals(p.state()),"NOT_OPEN");
        long slot=baseline?0:hot.reserve(actor,b,p);
        if(slot==-5){
            String meta=hot.redis.opsForValue().get("cb:req:"+b.request());
            if(meta!=null) check(meta.startsWith(actor.id()+":"+b.patient()+":"+b.period()+":"),"REQUEST_CONFLICT");
            Request now=orders.request(b.request());
            if(now==null)return new Receipt(b.request(),"PENDING");
            same(now,actor,b);return receipt(now);
        }
        check(slot>=0,slot==-1?"FULL":slot==-2?"NOT_OPEN":"DUPLICATE");
        Request r=new Request(b.request(),actor.id(),b.patient(),b.period(),slot,"PENDING",System.currentTimeMillis());
        Receipt result;
        try {
            result=tx.execute(s->commit(r,actor,b,baseline));
        }catch(DataAccessException|TransactionException error){
            log.warn("Booking requires reconciliation request={} exception={}",r.id(),error.getClass().getSimpleName());
            return new Receipt(r.id(),"PENDING");
        }catch(Failure rejected){
            if(!baseline) reconcile(r,p.shiftId());
            throw rejected;
        }
        if(!baseline){
            try {hot.settle(r,p.shiftId(),false);}
            catch(DataAccessException err){log.warn("Deferred Redis cleanup request={}",r.id());}
        } else hot.refresh(p.id());
        return result;
    }
    private Receipt commit(Request r,Actor actor,Booking b,boolean baseline){
        orders.admit(r);
        Request locked=orders.lockRequest(r.id());
        same(locked,actor,b);
        if(!locked.state().equals("PENDING"))return receipt(locked);
        Period p=found(db.lock(r.periodId()));
        long now=db.now();
        check(p.active(now),"NOT_OPEN");
        sessions.access(actor,r.patientId());
        Long idSlot=baseline?orders.first(p.id()):Long.valueOf(r.slotId());
        check(idSlot!=null,"FULL");
        Slot slot=found(orders.slot(idSlot));
        check(slot.periodId()==p.id()&&slot.state().equals("OPEN"),"FULL");
        String visit=id();
        check(orders.take(r.patientId(),p.shiftId(),visit,"BOOKED")==1,"DUPLICATE");
        check(orders.transition(slot.id(),"OPEN",null,"BOOKED",visit)==1,"FULL");
        orders.visit(new Visit(visit,actor.id(),r.patientId(),p.id(),slot.id(),"BOOKED","R:"+r.id(),now));
        check(orders.finish(r.id(),"SUCCESS")==1,"REQUEST_CONFLICT");
        return new Receipt(visit,"BOOKED");
    }
    // Settlement is outside the admission transaction. An unknown commit cannot be compensated by timeout alone.
    void reconcile(Request r,long shift){
        tx.executeWithoutResult(s->{
            orders.admit(r);
            Request current=orders.lockRequest(r.id());
            if(current.state().equals("PENDING"))orders.finish(r.id(),"TERMINATED");
        });
        tx.executeWithoutResult(s->{
            Period p=found(db.lock(r.periodId()));
            Slot slot=found(orders.slot(r.slotId()));
            hot.settle(r,shift,slot.state().equals("OPEN") && p.active(db.now()));
        });
    }
    void recover(){
        var ids=hot.redis.opsForZSet().rangeByScore("cb:pending",0,System.currentTimeMillis()-15000,0,100);
        if(ids==null)return;
        for(String r:ids){
            String value=hot.redis.opsForValue().get("cb:req:"+r);
            if(value==null)continue;
            long[] fields=Arrays.stream(value.split(":")).mapToLong(Long::parseLong).toArray();
            reconcile(new Request(r,fields[0],fields[1],fields[2],fields[4],"PENDING",db.now()),fields[3]);
        }
    }
}

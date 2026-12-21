package com.clinicbook;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static com.clinicbook.Domain.*;

@RestController
@RequestMapping("/api")
class Handover {
    private final BookingMapper orders;
    private final ScheduleMapper db;
    private final TransactionTemplate tx;
    private final HotData hot;
    private final Sessions sessions;
    private final EventMapper events;
    private final long holdMillis;
    @Value("${clinic.bench}") boolean bench;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(Handover.class);
    Handover(BookingMapper o,ScheduleMapper d,TransactionTemplate t,HotData h,Sessions s,EventMapper e,
             @Value("${clinic.hold-ms}") long ms){
        orders=o;db=d;tx=t;hot=h;sessions=s;events=e;
        if(ms<=0)throw new IllegalArgumentException("positive hold-ms required");
        holdMillis=ms;
    }
    private void emit(String kind,String ref,long patient,long actor,long pid,long slot,long deadline,long now){
        events.emit(new Event(id(),kind,ref,patient,actor,pid,slot,deadline,now,"PENDING",0,null,0));
    }
    private void refresh(long pid){
        hot.refresh(pid);hot.refreshQueue(pid);
    }
    @PostMapping("/waitlist")
    Receipt join(@RequestAttribute Actor actor,@RequestBody Ticket ticket){
        Receipt receipt=tx.execute(st->{
            Period p=found(db.lock(ticket.period()));
            sessions.access(actor,ticket.patient());
            long now=db.now();
            check(p.active(now),"NOT_OPEN");
            String existing=orders.eligibility(ticket.patient(),p.shiftId());
            if(existing!=null){
                Entry previous=orders.entry(existing);
                check(previous!=null && previous.periodId()==p.id() && previous.state().equals("WAITING"),"DUPLICATE");
                return new Receipt(previous.id(),previous.state());
            }
            if(orders.first(p.id())!=null){
                boolean allocating=Boolean.TRUE.equals(hot.redis.hasKey("cb:ready:"+p.id()))
                    && Long.valueOf(0).equals(hot.redis.opsForSet().size("cb:free:"+p.id()));
                throw new Failure(409,allocating?"ALLOCATING":"SLOTS_AVAILABLE");
            }
            var q=new Entry(id(),actor.id(),ticket.patient(),p.id(),p.lastSeq()+1,"WAITING",now);
            check(orders.take(q.patientId(),p.shiftId(),q.id(),"WAITING")==1,"DUPLICATE");
            orders.increment(p.id());
            orders.enqueue(q);
            return new Receipt(q.id(),q.state());
        });
        hot.refreshQueue(ticket.period());
        return receipt;
    }

    @PostMapping("/waitlist/{id}/exit")
    Receipt exit(@RequestAttribute Actor actor,@PathVariable String id){
        var q=found(orders.entry(id));
        sessions.access(actor,q.patientId());
        tx.executeWithoutResult(st->{
            Period p=db.lock(q.periodId());
            sessions.access(actor,q.patientId());
            if("WITHDRAWN".equals(orders.entry(id).state()))return;
            check(orders.setEntry(id,"WAITING","WITHDRAWN")==1,"NOT_WAITING");
            check(orders.release(q.patientId(),p.shiftId(),id)==1,"CONFLICT");
        });
        hot.refreshQueue(q.periodId());
        return new Receipt(id,"WITHDRAWN");
    }

    @PostMapping("/waitlist/{id}/subscribe")
    Object subscribe(@RequestAttribute Actor actor,@PathVariable String id){
        Entry q=found(orders.entry(id));
        sessions.access(actor,q.patientId());
        permit(actor.id()==q.accountId());
        check(q.state().equals("WAITING"),"NOT_WAITING");
        events.subscribe(id,actor.id(),db.now());
        return Map.of("ok",true);
    }

    @PostMapping("/bookings/{id}/cancel")
    Receipt cancel(@RequestAttribute Actor actor,@PathVariable String id){
        Visit initial=found(orders.visitById(id));
        sessions.access(actor,initial.patientId());
        Receipt result=tx.execute(st->{
            Period p=db.lock(initial.periodId());
            Slot slot=found(orders.slot(initial.slotId()));
            Visit v=orders.visitById(id);
            sessions.access(actor,v.patientId());
            if(!v.state().equals("BOOKED"))return new Receipt(id,v.state());
            long now=db.now();
            check(now<p.cancels(),"CANCEL_WINDOW_CLOSED");
            check(id.equals(slot.ref()) && orders.cancel(id,"CANCELLED")==1,"CONFLICT");
            check(orders.release(v.patientId(),p.shiftId(),id)==1,"CONFLICT");
            assign(p,slot,now);
            return new Receipt(id,"CANCELLED");
        });
        refresh(initial.periodId());
        return result;
    }

    // Caller owns the period and slot locks. Never expose a returned slot before awarding the queue.
    private void assign(Period p,Slot slot,long now){
        if(p.active(now)){
            Entry q;
            while((q=orders.head(p.id()))!=null){
                String hold=id();
                if(orders.change(q.patientId(),p.shiftId(),q.id(),hold,"HELD")==0){
                    orders.setEntry(q.id(),"WAITING","CLOSED");continue;
                }
                long expires=Math.min(now+holdMillis,p.closes());
                check(orders.setEntry(q.id(),"WAITING","HELD")==1,"CONFLICT");
                orders.hold(new Hold(hold,q.id(),p.id(),slot.id(),q.patientId(),"HELD",expires,now));
                check(orders.transition(slot.id(),slot.state(),slot.ref(),"HELD",hold)==1,"CONFLICT");
                emit("HELD",hold,q.patientId(),q.accountId(),p.id(),slot.id(),expires,now);
                emit("EXPIRE",hold,q.patientId(),q.accountId(),p.id(),slot.id(),expires,now);
                return;
            }
        }
        check(orders.transition(slot.id(),slot.state(),slot.ref(),p.active(now)?"OPEN":"CLOSED",null)==1,"CONFLICT");
    }

    @PostMapping("/holds/{id}/confirm")
    Receipt confirm(@RequestAttribute Actor actor,@PathVariable String id){
        return decide(actor,id,true);
    }
    @PostMapping("/holds/{id}/decline")
    Receipt decline(@RequestAttribute Actor actor,@PathVariable String id){
        return decide(actor,id,false);
    }
    private Receipt decide(Actor actor,String id,boolean confirm){
        Hold initial=found(orders.getHold(id));
        sessions.access(actor,initial.patientId());
        Receipt result=tx.execute(st->{
            Period p=db.lock(initial.periodId());
            Slot slot=found(orders.slot(initial.slotId()));
            var h=orders.getHold(id);
            sessions.access(actor,h.patientId());
            long now=db.now();
            if(confirm && h.state().equals("CONFIRMED")){
                Visit v=found(orders.bySource("H:"+id));
                return new Receipt(v.id(),v.state());
            }
            if(!confirm&&h.state().equals("DECLINED"))return new Receipt(id,h.state());
            check(current(slot,h) && now<h.expires() && p.active(now),"HOLD_INVALID");
            if(!confirm){
                releaseHold(p,h,"DECLINED",now);assign(p,slot,now);
                return new Receipt(id,"DECLINED");
            }
            String visit=id();
            check(orders.transition(slot.id(),"HELD",id,"BOOKED",visit)==1,"CONFLICT");
            check(orders.change(h.patientId(),p.shiftId(),id,visit,"BOOKED")==1,"CONFLICT");
            check(orders.setHold(id,"CONFIRMED")==1&&orders.setEntry(h.queueId(),"HELD","BOOKED")==1,"CONFLICT");
            orders.visit(new Visit(visit,actor.id(),h.patientId(),p.id(),slot.id(),"BOOKED","H:"+id,now));
            emit("CONFIRMED",id,h.patientId(),actor.id(),p.id(),slot.id(),h.expires(),now);
            return new Receipt(visit,"BOOKED");
        });
        refresh(initial.periodId());
        return result;
    }
    private boolean current(Slot slot,Hold h){
        return h!=null && slot!=null && slot.state().equals("HELD") && h.state().equals("HELD")
            && h.id().equals(slot.ref()) && slot.periodId()==h.periodId() && slot.id()==h.slotId();
    }
    private void releaseHold(Period p,Hold h,String reason,long now){
        check(orders.setHold(h.id(),reason)==1&&orders.setEntry(h.queueId(),"HELD",reason)==1,"CONFLICT");
        check(orders.release(h.patientId(),p.shiftId(),h.id())==1,"CONFLICT");
        emit(reason,h.id(),h.patientId(),orders.entry(h.queueId()).accountId(),p.id(),h.slotId(),h.expires(),now);
    }
    boolean expire(Expiry event){
        boolean advanced=Boolean.TRUE.equals(tx.execute(st->{
            Period p=db.lock(event.period());
            if(p==null)return false;
            Slot slot=orders.slot(event.slot());
            Hold h=orders.getHold(event.hold());
            long now=db.now();
            if(!current(slot,h)||h.periodId()!=p.id()||now<h.expires())return false;
            releaseHold(p,h,"EXPIRED",now);
            assign(p,slot,now);
            return true;
        }));
        if(advanced){
            if(bench)log.info("Expiry committed hold={} observedMs={} source={}",event.hold(),
                System.currentTimeMillis(),"scan".equals(event.eventId())?"scan":"event");
            refresh(event.period());
        }
        return advanced;
    }

    private void closePeriod(Period p,boolean stop,long now){
        String message=stop?"STOP":"CLOSED";
        if(stop)for(Visit v:orders.booked(p.id())){
            check(orders.cancel(v.id(),"STOPPED")==1,"CONFLICT");
            orders.release(v.patientId(),p.shiftId(),v.id());
            check(orders.transition(v.slotId(),"BOOKED",v.id(),"CLOSED",null)==1,"CONFLICT");
            emit("STOP",v.id(),v.patientId(),v.accountId(),p.id(),v.slotId(),0,now);
        }
        for(Hold h:orders.held(p.id())){
            releaseHold(p,h,message,now);
            check(orders.transition(h.slotId(),"HELD",h.id(),"CLOSED",null)==1,"CONFLICT");
        }
        for(Entry q:orders.waiting(p.id())){
            orders.release(q.patientId(),p.shiftId(),q.id());
            orders.setEntry(q.id(),"WAITING",message);
            emit(message,q.id(),q.patientId(),q.accountId(),p.id(),0,0,now);
        }
        orders.closeUnused(p.id());
    }
    void end(long id){
        tx.executeWithoutResult(st->{
            Period p=db.lock(id);
            long now=db.now();
            if(p==null||!p.state().equals("PUBLISHED")||p.closes()>now)return;
            closePeriod(p,false,now);
            db.end(p.id());
        });
        refresh(id);
    }
    record Reason(String reason){}
    @GetMapping("/admin/shifts/{id}/impact")
    Object impact(@PathVariable long id){
        return tx.execute(st->{
            found(db.shift(id));
            int visits=0,held=0,waiting=0;
            for(Period p:db.periods(id)){
                visits+=orders.booked(p.id()).size();held+=orders.held(p.id()).size();
                waiting+=orders.waiting(p.id()).size();
            }
            return Map.of("visits",visits,"held",held,"waiting",waiting);
        });
    }
    @PostMapping("/admin/shifts/{id}/stop")
    Receipt stop(@PathVariable long id,@RequestBody Reason body){
        require(body.reason()!=null&&!body.reason().isBlank()&&body.reason().length()<=180,"INVALID_REASON");
        var periods=new ArrayList<Long>();
        tx.executeWithoutResult(st->{
            var s=found(db.shift(id));
            if("STOPPED".equals(s.get("state")))return;
            check("PUBLISHED".equals(s.get("state")),"NOT_PUBLISHED");
            var ps=db.periods(id);
            long now=db.now();
            for(Period p:ps){
                closePeriod(p,true,now);
                periods.add(p.id());
            }
            db.periodState(id,"STOPPED");
            db.status(id,"STOPPED",body.reason());
        });
        periods.forEach(this::refresh);
        tx.executeWithoutResult(st->{
            var sh=db.shift(id);
            long dept=db.lockDoctor(((Number)sh.get("doctor_id")).longValue());
            hot.invalidate(dept,sh.get("day_key").toString());
        });
        return new Receipt(""+id,"STOPPED");
    }
}

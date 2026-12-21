package com.clinicbook;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.slf4j.*;
import static com.clinicbook.Domain.*;

@Service
class Dispatch {
    private static final Logger log=LoggerFactory.getLogger(Dispatch.class);
    final ScheduleMapper db;
    final BookingMapper orders;
    final EventMapper events;
    final IdentityMapper users;
    final Handover transfer;
    final RocketExpiry mq;
    final WeChat wx;
    final java.util.concurrent.atomic.AtomicLong expiryQueries=new java.util.concurrent.atomic.AtomicLong();
    Dispatch(ScheduleMapper s,BookingMapper b,EventMapper o,IdentityMapper u,Handover h,ObjectProvider<RocketExpiry> q,WeChat w){
        db=s;orders=b;events=o;users=u;transfer=h;mq=q.getIfAvailable();wx=w;
    }

    // A short, auto-committed lease precedes any network I/O. An expired owner cannot mark a new lease as sent.
    void deliver(){
        for(Event e:events.pending(db.now())){
            long now=db.now();
            String lease=id();
            if(events.claim(e.id(),now,now+30000,lease)!=1)continue;
            try{
                if("EXPIRE".equals(e.kind())){
                    var msg=new Expiry(e.id(),e.periodId(),e.slotId(),e.ref(),e.expires());
                    if(now>=e.expires())transfer.expire(msg);
                    else if(mq!=null)mq.send(msg);
                    else {events.complete(e.id(),lease,"SCAN",0,0);continue;}
                }else{
                    notify(e,now);
                }
                events.complete(e.id(),lease,"SENT",0,0);
            }catch(Exception ex){
                log.warn("Retry event={} type={} error={}",e.id(),e.kind(),ex.getClass().getSimpleName());
                events.complete(e.id(),lease,e.retries()>=7?"FAILED":"PENDING",now+(1000L<<Math.min(e.retries(),6)),1);
            }
        }
    }
    private void notify(Event e,long now){
        // Keep the inbox history even if confirmation won the race with delivery.
        events.notifyLocal(e);
        if(!"HELD".equals(e.kind()))return;
        Hold h=orders.getHold(e.ref());
        if(h==null||!h.state().equals("HELD")||now>=h.expires())return;
        if(wx.template.isBlank() || users.bound(e.accountId(),e.patientId())==0)return;
        String open=users.openid(e.accountId());
        if(open==null || events.subscription(h.queueId(),e.accountId(),"GRANTED","SENDING",now)!=1)return;
        try{
            wx.send(open,h.expires());
            events.subscription(h.queueId(),e.accountId(),"SENDING","SENT",db.now());
        }catch(Exception ex){
            events.subscription(h.queueId(),e.accountId(),"SENDING","GRANTED",db.now());
            throw ex;
        }
    }
    void scan(){
        long now=db.now();
        expiryQueries.incrementAndGet();
        for(Hold h:orders.due(now)){
            try{
                boolean advanced=transfer.expire(new Expiry("scan",h.periodId(),h.slotId(),h.id(),h.expires()));
                if(advanced)log.info("Scanned expired hold={}",h.id());
            }catch(RuntimeException e){log.warn("Expiry scan failed hold={}",h.id(),e);}
        }
        for(Long p:db.duePeriods(now))transfer.end(p);
    }
}

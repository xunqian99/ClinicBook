package com.clinicbook;

import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import static com.clinicbook.Domain.*;
import static java.util.Map.of;

@RestController
@RequestMapping("/api")
class ScheduleApi {
    final ScheduleMapper db;
    final HotData cache;
    final TransactionTemplate tx;
    final EventMapper events;
    final WeChat wx;
    final Dispatch dispatch;
    @Value("${clinic.demo}") boolean demo;
    @Value("${clinic.bench}") boolean bench;
    ScheduleApi(ScheduleMapper m,HotData c,TransactionTemplate t,EventMapper e,WeChat w,Dispatch d){
        db=m;cache=c;tx=t;events=e;wx=w;dispatch=d;
    }
    @GetMapping("/catalog") Object catalog(){
        return of("departments",db.departments(),"doctors",db.doctors(),"demo",demo,"template",wx.template,"now",db.now());
    }
    @GetMapping("/schedule") Object schedule(@RequestParam long department,@RequestParam String date,
                                             @RequestParam(defaultValue="1") int days,
                                             @RequestParam(defaultValue="false") boolean baseline){
        require(department>0 && days>=1 && days<=7 && date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"),"INVALID_QUERY");
        permit(!baseline||bench);
        LocalDate first;
        try { first=LocalDate.parse(date); }
        catch(DateTimeParseException e){throw new Failure(400,"INVALID_QUERY");}
        require(first.getYear()>=1000 && first.plusDays(days-1).getYear()<=9999,"INVALID_QUERY");
        var result=cache.calendar(department,first,days,baseline);
        return of("items",result.items(),"degraded",result.degraded(),"now",System.currentTimeMillis());
    }
    @GetMapping("/admin/shifts") Object shifts(){return of("items",db.shifts());}
    @GetMapping("/admin/shifts/{id}") Object detail(@PathVariable long id){
        var periods=db.summary(id);
        if(periods.isEmpty())throw new Failure(404,"NOT_FOUND");
        return of("periods",periods);
    }
    @GetMapping("/admin/stats") Object stats(){
        long now=db.now();
        var pending=cache.redis.opsForZSet();
        var first=pending.rangeWithScores("cb:pending",0,0);
        long since=first==null||first.isEmpty()?now:first.iterator().next().getScore().longValue();
        return of("scheduleQueries",cache.reads.get(),"cache",cache.stats(),"outbox",events.stats(),
            "expiryQueries",dispatch.expiryQueries.get(),"overdueMs",now-events.oldestExpiry(now),
            "pendingRequests",pending.size("cb:pending"),"oldestPendingMs",Math.max(0,now-since));
    }
    record Item(String name,long department){}
    @PostMapping("/admin/departments") Object dept(@RequestBody Item i){
        require(i.name()!=null&&!i.name().isBlank()&&i.name().length()<=64,"BAD_NAME");
        db.addDept(i.name().trim());
        cache.invalidate(List.of(HotData.DEPARTMENTS));
        return catalog();
    }
    @PostMapping("/admin/doctors") Object doctor(@RequestBody Item i){
        require(i.name()!=null&&!i.name().isBlank()&&i.name().length()<=64&&i.department()>0,"BAD_DOCTOR");
        db.addDoctor(i.department(),i.name().trim());return catalog();
    }
    @PostMapping("/admin/shifts") Object draft(@RequestBody Draft d){return save(0,d);}
    @PostMapping("/admin/shifts/{id}/edit") Object edit(@PathVariable long id,@RequestBody Draft d){return save(id,d);}
    Object save(long edit,Draft d){
        require(d.periods()!=null && !d.periods().isEmpty() && d.periods().size()<=48,"INVALID_PERIODS");
        var list=d.periods().stream().sorted(Comparator.comparingLong(Window::starts)).toList();
        var first=local(list.get(0).starts());
        String date=first.toLocalDate().toString(),half=first.getHour()<12?"AM":"PM";
        long previous=0;
        for(Window w:list){
            require(w.capacity()>0 && w.capacity()<=1000 && w.opens()<Math.min(w.cancels(),w.closes())
               && Math.max(w.cancels(),w.closes())<=w.starts() && w.starts()>=previous && w.ends()>w.starts()
               && first.toLocalDate().equals(local(w.ends()-1).toLocalDate())
               && (local(w.ends()-1).getHour()<12)==(first.getHour()<12),"INVALID_PERIOD");
            previous=w.ends();
        }
        var changed=new ArrayList<>(List.of(HotData.PERIOD_LIMIT));
        var result=tx.execute(s->{
            found(db.lockDoctor(d.doctorId()));
            long id=edit;
            if(edit==0){db.draft(d.doctorId(),date,half);id=db.lastId();}
            else {
                check(db.edit(id,d.doctorId(),date,half)==1,"NOT_DRAFT");
                for(Period p:db.periods(id))changed.add("cb:meta:"+p.id());
                db.clearPeriods(id);
            }
            for(Window w:list)db.addPeriod(id,w);
            for(Period p:db.periods(id))changed.add("cb:meta:"+p.id());
            return of("id",id);
        });
        cache.invalidate(changed);
        return result;
    }
    @PostMapping("/admin/shifts/{id}/publish") Object publish(@PathVariable long id){
        var result=tx.execute(s->{
            var sh=found(db.shift(id));
            long doc=((Number)sh.get("doctor_id")).longValue();
            long dept=found(db.lockDoctor(doc));
            String day=sh.get("day_key").toString();
            var periods=db.periods(id);
            if(!"PUBLISHED".equals(sh.get("state"))){
                check("DRAFT".equals(sh.get("state")),"STOPPED");
                check(db.overlap(doc,day,sh.get("half_day").toString())==0,"DOCTOR_CONFLICT");
                for(Period p:periods){
                    check(p.closes()>db.now(),"ALREADY_CLOSED");
                    db.createSlots(Collections.nCopies(p.capacity(),p.id()));
                }
                db.status(id,"PUBLISHED",null);db.periodState(id,"PUBLISHED");
            }
            return new ShiftSnapshot(dept,day,periods);
        });
        cache.invalidate(result);
        return of("id",id,"state","PUBLISHED");
    }
}

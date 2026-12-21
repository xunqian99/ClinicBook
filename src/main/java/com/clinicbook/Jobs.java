package com.clinicbook;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="clinic.jobs",havingValue="true")
class Jobs {
    final Dispatch dispatch;
    final BookingApi booking;
    final HotData cache;
    Jobs(Dispatch d,BookingApi b,HotData c){dispatch=d;booking=b;cache=c;}
    @Scheduled(fixedDelay=250) void send(){dispatch.deliver();}
    @Scheduled(fixedDelayString="${clinic.scan-ms}") void scan(){dispatch.scan();}
    @Scheduled(fixedDelay=5000) void reconcile(){booking.recover();}
    @Scheduled(fixedDelay=30000) void warm(){
        long now=cache.schedule.now();
        for(var row:cache.schedule.warm(now,now+300000))
            cache.calendar(((Number)row.get("department")).longValue(),
                java.time.LocalDate.parse(row.get("dayKey").toString()),1,false);
    }
}

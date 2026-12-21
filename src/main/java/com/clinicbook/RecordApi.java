package com.clinicbook;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import static com.clinicbook.Domain.*;

@RestController
@RequestMapping("/api")
class RecordApi {
    final BookingMapper orders;
    final Sessions sessions;
    final HotData cache;
    RecordApi(BookingMapper b,Sessions a,HotData h){orders=b;sessions=a;cache=h;}
    @GetMapping("/records")
    Object records(@RequestAttribute Actor actor,@RequestParam long patient){
        sessions.access(actor,patient);
        var queue=orders.queues(patient);
        for(var q:queue)if("WAITING".equals(q.get("state")))
            q.put("ahead",cache.ahead(((Number)q.get("period_id")).longValue(),q.get("id").toString()));
        return Map.of("appointments",orders.visits(patient),"queues",queue,"notices",orders.notices(patient),"now",System.currentTimeMillis());
    }
}

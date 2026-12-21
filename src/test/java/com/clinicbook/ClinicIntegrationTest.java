package com.clinicbook;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.assertThat;
import static java.util.Map.of;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "spring.datasource.url=jdbc:mysql://127.0.0.1:${CLINIC_DB_PORT:13316}/clinicbook_test?serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true",
    "spring.redis.database=13", "clinic.demo=true", "clinic.mq=false", "clinic.jobs=false",
    "spring.sql.init.mode=always", "spring.sql.init.data-locations=classpath:demo.sql"})
@EnabledIfEnvironmentVariable(named="CLINIC_IT", matches="true")
class ClinicIntegrationTest {
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate db;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
    String admin, a, b, c, family;
    long start;
    String date;
    record Reply(int status, Map<String,Object> body) {
        String get(String key) {return Objects.toString(body.get(key),"");}
        String id() { return get("id"); }
        Reply expect(int code) {
            assertThat(status).as("Response %s", body).isEqualTo(code);
            return this;
        }
    }
    @SuppressWarnings({"rawtypes","unchecked"})
    Reply call(String token,String path,Object data) {
        HttpHeaders h=new HttpHeaders();
        h.set("Authorization",token);
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> response=http.exchange("/api/"+path, data==null?HttpMethod.GET:HttpMethod.POST,
            new HttpEntity<>(data,h),Map.class);
        return new Reply(response.getStatusCodeValue(),response.getBody());
    }
    String login(String phone) {
        var code=call("","auth/code",of("phone",phone)).expect(200).get("code");
        return call("","auth/login",of("phone",phone,"code",code)).expect(200).get("token");
    }
    int count(String table) {return db.queryForObject("select count(*) from "+table,Integer.class);}
    Map<String,Object> period(int offset,int n) {
        long t=start+offset*1800000L;
        return of("starts",t,"ends",t+1800000,"opens",start-172800000L,"closes",t-3600000,"cancels",t,"capacity",n);
    }
    Map<String,Object> draft(int n) {return of("doctorId",1,"periods",List.of(period(0,n),period(1,1)));}
    void publish(int n) {
        String id=call(admin,"admin/shifts",draft(n)).expect(200).id();
        call(admin,"admin/shifts/"+id+"/publish",of()).expect(200);
    }
    @BeforeEach void fixture() {
        assertThat(db.queryForObject("select database()",String.class)).isEqualTo("clinicbook_test");
        db.update("insert ignore into binding(account_id,patient_id) values(4,1)");
        for(String table:List.of("subscription","notice","outbox","holds","queue_entry","appointment","eligibility","booking_request","slot","period","shifts"))
            db.update("delete from "+table);
        Set<String> keys=redis.keys("cb:*");
        if(keys!=null && !keys.isEmpty())redis.delete(keys);
        start=LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1).atTime(9,0)
                .atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        date=Instant.ofEpochMilli(start).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
        admin=login("18800000000"); a=login("18800000001");b=login("18800000002");
        c=login("18800000003");family=login("18800000004");
    }
    String pid(int index) {return db.queryForList("select id from period order by starts",String.class).get(index);}
    String shift(){return db.queryForObject("select id from shifts",String.class);}
    String schedule(){return "schedule?department=1&date="+date;}
    @Test void calendarWeekIsBoundedAndKeepsTheSingleDayContract() {
        var first=LocalDate.parse(date).minusDays(1);
        var path="schedule?department=1&date="+first;
        String id=call(admin,"admin/shifts",draft(2)).expect(200).id();
        assertThat(call("",path+"&days=7",null).expect(200).body.get("items")).isEqualTo(List.of());
        call(admin,"admin/shifts/"+id+"/publish",of()).expect(200);
        assertThat(call("",path,null).expect(200).body.get("items")).isEqualTo(List.of());
        assertThat(call("",path+"&days=7",null).expect(200).body.get("items"))
            .isEqualTo(call("",schedule(),null).expect(200).body.get("items"));
        call("",path+"&days=8",null).expect(400);
        call("",path+"&days=0",null).expect(400);
        call("","schedule?department=1&date=2026-02-30",null).expect(400);
    }
    @Test void a01a02_sessionsAndRevocation() {
        String other=login("18800000001");
        call(other,"auth/logout",of()).expect(200);
        call(other,"patients",null).expect(401);
        call(a,"patients",null).expect(200);
        call(family,"records?patient=1",null).expect(200);
        call(a,"patients/1/revoke",of("accountId",4)).expect(200);
        call(family,"records?patient=1",null).expect(403);
        call(a,"records?patient=1",null).expect(200);
        call(b,"admin/shifts",draft(1)).expect(403);
        db.update("insert ignore into binding(account_id,patient_id) values(4,1)");
    }
    @Test void a03a04_publishOnceAndCache() {
        String id=call(admin,"admin/shifts",draft(1)).expect(200).id();
        assertThat(call("",schedule(),null).expect(200).body.get("items")).isEqualTo(List.of());
        for(int i=0;i<2;i++) call(admin,"admin/shifts/"+id+"/publish",of()).expect(200);
        assertThat(count("slot")).isEqualTo(2);
        assertThat(call("",schedule(),null).expect(200).get("items")).contains("available=1");
        String collision=call(admin,"admin/shifts",draft(1)).expect(200).id();
        call(admin,"admin/shifts/"+collision+"/publish",of()).expect(409);
        call(admin,"admin/shifts",draft(0)).expect(400);
    }
    @Test void a01a02_singleUseCodesAndAdminIsolation(){
        var phone="18800000001";
        var code=call("","auth/code",of("phone",phone)).expect(200).get("code");
        for(int i=0;i<2;i++)call("","auth/login",of("phone",phone,"code",code)).expect(i==0?200:403);
        var invite=call(a,"patients/1/invite",of()).expect(200).get("code");
        try {
            call(admin,"patients/1/bind",of("code",invite)).expect(403);
            call(c,"patients/1/bind",of("code",invite)).expect(200);
            call(b,"patients/1/bind",of("code",invite)).expect(403);
            call(c,"records?patient=1",null).expect(200);
            call(a,"patients/1/revoke",of("accountId",3)).expect(200);
            call(c,"records?patient=1",null).expect(403);
        }finally{db.update("delete from binding where account_id in (10,2,3) and patient_id=1");}
    }
    @Test void f11_oldNotificationShowsOutcomeOfItsOwnRound(){
        var h=giveToB();
        call(b,"holds/"+h.id()+"/decline",of()).expect(200);
        dispatch.deliver();
        String history=call(b,"records?patient=2",null).expect(200).get("notices");
        assertThat(history).contains("kind=HELD","holdState=DECLINED").doesNotContain("holdState=HELD");
        assertThat(orders.getHold(active()).patientId()).isEqualTo(3);
    }
    @Test void f12_naturalEndKeepsBookedPatients(){
        var h=giveToB();
        book(a,1,pid(1),key()).expect(200);
        db.update("update period set closes=?",scheduleDb.now()-1);
        dispatch.scan();
        assertThat(count("holds where state='HELD'")).isZero();
        assertThat(count("queue_entry where state='WAITING'")).isZero();
        assertThat(count("appointment where state='BOOKED'")).isOne();
        assertThat(count("slot where state='OPEN'")).isZero();
        call(b,"holds/"+h.id()+"/confirm",of()).expect(409);
    }
    Reply book(String who,int patient,String period,String request) {
        return call(who,"bookings",of("patient",patient,"period",period,"request",request));
    }
    static String key(){return UUID.randomUUID().toString();}
    @Test void a03_adminReadsEditableDraftAndAggregateOnly(){
        String id=call(admin,"admin/shifts",draft(1)).expect(200).id();
        String detail="admin/shifts/"+id;
        call(a,detail,null).expect(403);
        assertThat(call(admin,detail,null).expect(200).get("periods")).contains("capacity=1");
        call(admin,detail+"/edit",draft(2)).expect(200);
        call(admin,detail+"/publish",of()).expect(200);
        call(admin,detail+"/edit",draft(3)).expect(409);
        book(a,1,pid(0),key()).expect(200);
        var summary=call(admin,detail,null).expect(200);
        assertThat(summary.get("periods")).contains("capacity=2","booked=1").doesNotContain("account","patient","phone");
    }
    @Test void a05_repeatAndCancel() {
        publish(1);
        String r=key(),p=pid(0),id=book(a,1,p,r).expect(200).id();
        assertThat(id).isNotEmpty();
        assertThat(book(a,1,p,r).expect(200).id()).isEqualTo(id);
        book(a,1,pid(1),r).expect(409);
        call(b,"bookings/"+id+"/cancel",of()).expect(403);
        call(a,"bookings/"+id+"/cancel",of()).expect(200);
        call(a,"bookings/"+id+"/cancel",of()).expect(200);
        assertThat(book(a,1,p,r).expect(200).get("state")).isEqualTo("CANCELLED");
        assertThat(count("appointment")).isOne();
        assertThat(count("eligibility")).isZero();
        book(b,2,p,key()).expect(200);
    }
    List<Reply> race(List<Callable<Reply>> tasks) throws Exception {
        var pool=Executors.newFixedThreadPool(tasks.size());
        try {
            var barrier=new CyclicBarrier(tasks.size());
            List<Future<Reply>> results=new ArrayList<>();
            for(var t:tasks)results.add(pool.submit(()->{barrier.await(15,TimeUnit.SECONDS);return t.call();}));
            List<Reply> all=new ArrayList<>();
            for(var f:results)all.add(f.get(30,TimeUnit.SECONDS));
            return all;
        } finally {pool.shutdownNow();}
    }
    @Test void c02_samePatientDifferentChannels() throws Exception {
        publish(1);
        var p=pid(0);var q=pid(1);
        assertThat(race(List.of(()->book(a,1,p,key()),()->book(family,1,q,key()))))
            .extracting(Reply::status).containsExactlyInAnyOrder(200,409);
        assertThat(count("appointment")).isOne();
        assertThat(count("eligibility")).isOne();
        assertThat(count("slot where state='OPEN'")).isOne();
    }
    Reply join(String who,int id,String p){return call(who,"waitlist",of("patient",id,"period",p));}
    String active(){return db.queryForObject("select id from holds where state='HELD'",String.class);}
    @Test void a06a07_queueOrderAndHandover(){
        publish(1);
        var p=pid(0);
        String booking=book(a,1,p,key()).expect(200).id();
        String w=join(b,2,p).expect(200).id();
        assertThat(join(b,2,p).expect(200).id()).isEqualTo(w);
        String w2=join(c,3,p).expect(200).id();
        call(b,"waitlist/"+w+"/exit",of()).expect(200);
        assertThat(join(b,2,p).expect(200).id()).isNotEqualTo(w);
        redis.delete("cb:queue:"+p);
        call(a,"bookings/"+booking+"/cancel",of()).expect(200);
        String first=active();
        assertThat(db.queryForObject("select queue_id from holds where id=?",String.class,first)).isEqualTo(w2);
        book(a,1,p,key()).expect(409);
        call(c,"holds/"+first+"/decline",of()).expect(200);
        String second=active();
        assertThat(second).isNotEqualTo(first);
        String id=call(b,"holds/"+second+"/confirm",of()).expect(200).id();
        assertThat(call(b,"holds/"+second+"/confirm",of()).expect(200).id()).isEqualTo(id);
        assertThat(count("appointment where state='BOOKED'")).isOne();
        assertThat(count("outbox where kind='EXPIRE'")).isEqualTo(2);
    }
    @Test void a10_stopIsTerminal(){
        publish(1);
        String p=pid(0);
        String id=book(a,1,p,key()).expect(200).id();
        join(b,2,p).expect(200); join(c,3,p).expect(200);
        call(a,"bookings/"+id+"/cancel",of()).expect(200);
        String hold=active();
        book(a,1,pid(1),key()).expect(200);
        for(int i=0;i<2;i++)call(admin,"admin/shifts/"+shift()+"/stop",of("reason","医生停诊")).expect(200);
        call(b,"holds/"+hold+"/confirm",of()).expect(409);
        assertThat(count("slot where state!='CLOSED'")).isZero();
        assertThat(count("eligibility")).isZero();
        assertThat(count("outbox where kind='STOP'")).isEqualTo(3);
    }
    @Autowired Handover transfer;
    @Autowired ScheduleMapper scheduleDb;
    @Autowired BookingMapper orders;
    @Autowired Dispatch dispatch;
    @Test void c07c08_staleEventMustNeverReleaseSecondHold() {
        publish(1);String p=pid(0);
        String id=book(a,1,p,key()).expect(200).id();
        join(b,2,p).expect(200);join(c,3,p).expect(200);
        call(a,"bookings/"+id+"/cancel",of()).expect(200);
        var first=orders.getHold(active());
        var e=new Domain.Expiry("old", first.periodId(),first.slotId(),first.id(),first.expires());
        transfer.expire(e);
        assertThat(active()).isEqualTo(first.id());
        db.update("update holds set expires=? where id=?",scheduleDb.now(),first.id());
        call(b,"holds/"+first.id()+"/confirm",of()).expect(409);
        transfer.expire(e);
        String next=active();
        assertThat(next).isNotEqualTo(first.id());
        db.update("update holds set expires=? where id=?",scheduleDb.now(),next);
        for(int i=0;i<100;i++) transfer.expire(e);
        assertThat(active()).isEqualTo(next);
        dispatch.scan();
        assertThat(count("holds where state='HELD'")).isZero();
        assertThat(count("slot where state='OPEN'")).isEqualTo(2);
    }
    @Test void c05_twoReturnsAndNoticeDeduplication() throws Exception {
        publish(2);String p=pid(0);
        String one=book(a,1,p,key()).expect(200).id();
        String two=book(family,4,p,key()).expect(200).id();
        var first=join(b,2,p).expect(200);join(c,3,p).expect(200);
        redis.opsForZSet().remove("cb:queue:"+p,first.id());
        var competing=race(List.of(()->call(a,"bookings/"+one+"/cancel",of()),
            ()->call(family,"bookings/"+two+"/cancel",of()),()->book(a,1,p,key())));
        competing.get(0).expect(200);competing.get(1).expect(200);competing.get(2).expect(409);
        assertThat(count("holds where state='HELD'")).isEqualTo(2);
        assertThat(count("eligibility where state='HELD'")).isEqualTo(2);
        dispatch.deliver();dispatch.deliver();
        assertThat(count("notice where kind='HELD'")).isEqualTo(2);
    }
    @Test void defaultHoldLastsOneHourPerPatientAndEventsUseTheSameDeadline(){
        var first=giveToB();
        call(b,"holds/"+first.id()+"/decline",of()).expect(200);
        var next=orders.getHold(active());
        assertThat(next.patientId()).isEqualTo(3);
        for(var hold:List.of(first,next)){
            assertThat(hold.expires()-hold.created()).isEqualTo(Duration.ofHours(1).toMillis());
            assertThat(db.queryForList("SELECT kind FROM outbox WHERE ref=? AND expires=?",
                String.class,hold.id(),hold.expires())).contains("HELD","EXPIRE");
        }
    }
    @Test void a08_deadlineAndGate() {
        publish(1); var p=pid(0);
        long now=scheduleDb.now();
        db.update("update period set opens=? where id=?",now+60000,p);
        book(a,1,p,key()).expect(409);
        db.update("update period set opens=?,closes=? where id=?",now,now+80000,p);
        redis.delete("cb:meta:"+p);
        String id=book(a,1,p,key()).expect(200).id();
        join(b,2,p).expect(200);
        call(a,"bookings/"+id+"/cancel",of()).expect(200);
        assertThat(orders.getHold(active()).expires()).isEqualTo(now+80000);
    }
    @Autowired Sessions sessions;
    @Autowired BookingApi booking;
    @Autowired HotData hot;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;

    @Test void c01_hundredKioskAndWechatSessionsOneSlot() throws Exception {
        publish(1);
        var p=pid(0);
        var jobs=new ArrayList<Callable<Reply>>();
        for(int j=0;j<100;j++){
            final int id=5000+j;
            db.update("insert ignore into account(id) values(?)",id);
            db.update("insert ignore into patient values(?,'test',?)",id,id);
            db.update("insert ignore into binding values(?,?)",id,id);
            var token=sessions.token(new Domain.Actor(id,false),j%2==0?"kiosk":"wechat").get("token").toString();
            jobs.add(()->book(token,id,p,key()));
        }
        var result=race(jobs);
        assertThat(result).filteredOn(r->r.status()==200 && "BOOKED".equals(r.get("state"))).hasSize(1);
        assertThat(result).filteredOn(r->r.status()==409).hasSize(99);
        assertThat(count("eligibility")).isOne();
        assertThat(count("appointment")).isOne();
        assertThat(redis.opsForSet().size("cb:free:"+p)).isZero();
    }
    @Test void c03_hundredColdReadsWithBookingRebuildOnlyOnce() throws Exception {
        publish(1);
        var p=pid(0);
        String query=schedule();
        long before=hot.reads.get();
        var tasks=new ArrayList<Callable<Reply>>();
        for(int i=0;i<100;i++)tasks.add(()->call("",query,null));
        tasks.add(()->book(a,1,p,key()));
        for(var r:race(tasks))r.expect(200);
        assertThat(call("",query,null).get("items")).contains("available=0");
        assertThat(hot.reads.get()-before).isOne();
    }
    @Test void c04_crashBeforeCommitImpossibleLateWriteAndLostResponse(){
        publish(1);
        String p=pid(0);
        String req=key();
        var period=hot.meta(Long.parseLong(p));
        var input=new Domain.Booking(1,period.id(),req);
        long slot=hot.reserve(new Domain.Actor(1,false),input,period);
        assertThat(slot).isPositive();
        assertThat(call(a,"bookings/requests/"+req,null).expect(200).get("state")).isEqualTo("PENDING");
        assertThat(join(b,2,p).expect(409).get("error")).isEqualTo("ALLOCATING");
        booking.recover();
        assertThat(redis.opsForSet().size("cb:free:"+p)).isZero();
        redis.opsForZSet().add("cb:pending",req,1);
        booking.recover();booking.recover();
        assertThat(book(a,1,p,req).expect(200).get("state")).isEqualTo("TERMINATED");
        assertThat(count("appointment")).isZero();
        assertThat(redis.opsForSet().size("cb:free:"+p)).isOne();
        String next=key(), visit=book(b,2,p,next).expect(200).id();
        assertThat(call(b,"bookings/requests/"+next,null).expect(200).id()).isEqualTo(visit);
        assertThat(book(b,2,p,next).expect(200).id()).isEqualTo(visit);
        assertThat(count("appointment")).isOne();
    }
    @Test void c04_databaseRollbackCannotLeakOrDuplicateSlot(){
        publish(1);
        var p=pid(0);String request=key();
        db.execute("CREATE TRIGGER clinic_test_appointment BEFORE INSERT ON appointment FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rollback test'");
        try {
            assertThat(book(a,1,p,request).expect(200).get("state")).isEqualTo("PENDING");
        }finally{db.execute("DROP TRIGGER IF EXISTS clinic_test_appointment");}
        assertThat(count("appointment")).isZero();
        assertThat(count("eligibility")).isZero();
        redis.opsForZSet().add("cb:pending",request,1);
        booking.recover();booking.recover();
        assertThat(redis.opsForSet().size("cb:free:"+p)).isOne();
        assertThat(call(a,"bookings/requests/"+request,null).get("state")).isEqualTo("TERMINATED");
    }
    @SuppressWarnings("unchecked")
    long cacheStat(String key){
        var stats=call(admin,"admin/stats",null).expect(200);
        assertThat(stats.body).containsKey("cache");
        return ((Number)((Map<String,Object>)stats.body.get("cache")).get(key)).longValue();
    }
    @Test void c11_emptyDaysAndUnknownDepartmentsDoNotCreateUserControlledKeys() throws Exception {
        publish(1);
        long before=hot.reads.get();
        var tasks=new ArrayList<Callable<Reply>>();
        for(int i=0;i<100;i++){
            String path="schedule?department="+(i%2==0?1:7000+i)+"&date="+LocalDate.parse(date).plusDays(i+1);
            tasks.add(()->call("",path,null));
        }
        for(var reply:race(tasks))assertThat(reply.expect(200).body.get("items")).isEqualTo(List.of());
        assertThat(hot.reads.get()).isEqualTo(before);
        assertThat(redis.keys("cb:calendar:*")).isEmpty();
        assertThat(call("",schedule(),null).expect(200).get("items")).contains("available=1");
        call(admin,"admin/shifts/"+shift()+"/stop",of("reason","临时停诊")).expect(200);
        assertThat(call("",schedule(),null).expect(200).get("items")).contains("STOPPED","available=0");
    }
    @Test void c11_periodMissesAreBoundedAndDraftChangesAreVisible() throws Exception {
        String id=call(admin,"admin/shifts",draft(1)).expect(200).id();
        var deleted=pid(0);
        book(a,1,deleted,key()).expect(409);
        call(admin,"admin/shifts/"+id+"/edit",draft(2)).expect(200);
        var jobs=new ArrayList<Callable<Reply>>();
        for(int i=0;i<12;i++)jobs.add(()->book(a,1,deleted,key()));
        for(var r:race(jobs))r.expect(404);
        join(b,2,deleted).expect(404);
        assertThat(redis.getExpire("cb:meta:"+deleted)).isBetween(1L,20L);
        long reads=cacheStat("periodQueries");
        for(int i=0;i<20;i++)book(a,1,""+(Long.MAX_VALUE-i),key()).expect(404);
        assertThat(cacheStat("periodQueries")).isEqualTo(reads);
        assertThat(redis.keys("cb:meta:*")).hasSize(1);
        assertThat(count("appointment")).isZero();
        String live=pid(0);
        book(a,1,live,key()).expect(409);
        call(admin,"admin/shifts/"+id+"/publish",of()).expect(200);
        book(a,1,live,key()).expect(200);
        assertThat(count("appointment")).isOne();
    }
    @Test void c12_weekMissesAreBatchedAndExpiryIsSpread(){
        for(int i=0;i<14;i++){
            var w=period(0,2);
            long t=start+i*86400000L;
            var data=of("doctorId",1,"periods",List.of(of("starts",t,"ends",t+1800000,"opens",w.get("opens"),
                "closes",t-3600000,"cancels",t,"capacity",2)));
            String id=call(admin,"admin/shifts",data).expect(200).id();
            call(admin,"admin/shifts/"+id+"/publish",of()).expect(200);
        }
        var first=LocalDate.parse(date);
        long before=hot.reads.get();
        for(var day:List.of(first,first.plusDays(7))){
            var res=call("","schedule?department=1&date="+day+"&days=7",null).expect(200);
            assertThat((List<?>)res.body.get("items")).hasSize(7);
        }
        assertThat(hot.reads.get()-before).isBetween(2L,3L);
        var days=new HashSet<Long>();
        var inventory=new HashSet<Long>();
        for(int i=0;i<14;i++){
            String p=pid(i);
            long ttl=redis.getExpire(hot.calendarKey(1,first.plusDays(i).toString()));
            long ready=redis.getExpire("cb:ready:"+p);
            assertThat(ttl).isBetween(230L,360L);
            assertThat(ready).isBetween(530L,660L);
            assertThat(redis.getExpire("cb:free:"+p)-ready).isBetween(9L,11L);
            days.add(ttl);inventory.add(ready);
        }
        assertThat(days).hasSizeGreaterThan(1);
        assertThat(inventory).hasSizeGreaterThan(1);
        assertThat(cacheStat("peakLoads")).isBetween(1L,cacheStat("maxLoads"));
    }
    @Test void c12_partialInventoryLossDoesNotLookFullOrReleaseAnInFlightReservation() throws Exception {
        publish(2);
        long p=Long.parseLong(pid(0));
        call("",schedule(),null).expect(200);
        var request=new Domain.Booking(1,p,key());
        assertThat(hot.reserve(new Domain.Actor(1,false),request,hot.meta(p))).isPositive();
        redis.delete("cb:free:"+p);
        long before=cacheStat("inventoryRebuilds");
        var tasks=new ArrayList<Callable<Reply>>();
        for(int i=0;i<20;i++)tasks.add(()->call("",schedule(),null));
        for(var reply:race(tasks))assertThat(reply.expect(200).get("items")).doesNotContain("available=0");
        assertThat(cacheStat("inventoryRebuilds")-before).isOne();
        assertThat(redis.opsForSet().size("cb:free:"+p)).isOne();
        redis.delete("cb:free:"+p);
        book(b,2,""+p,key()).expect(200);
        book(c,3,""+p,key()).expect(409);
        redis.opsForZSet().add("cb:pending",request.request(),1);
        booking.recover();
        assertThat(redis.opsForSet().size("cb:free:"+p)).isOne();
        assertThat(redis.getExpire("cb:free:"+p)).isPositive();
        assertThat(count("appointment")).isOne();
    }
    @Test void c12_oldFillCannotOverwriteAnInvalidation(){
        var cache=new ReadCache(redis,hot.redisson,hot.json);
        String key=hot.calendarKey(1,date);
        cache.fill(key,key,()->{
            hot.invalidate(List.of(key));
            return Map.of(key,List.of("stale"));
        });
        assertThat(redis.hasKey(key)).isFalse();
    }
    @Test void c13_redisOutageGivesReadOnlyCalendarAndRejectsMetadataReads(){
        publish(1);
        var disconnected=org.mockito.Mockito.mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.mockito.Mockito.when(disconnected.opsForValue())
            .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("test"));
        var isolated=new HotData(disconnected,tx,hot.redisson,orders,scheduleDb,hot.json);
        var api=new ScheduleApi(scheduleDb,isolated,tx,null,null,null);
        var result=(Map<?,?>)api.schedule(1,date,7,false);
        assertThat(result.get("degraded")).isEqualTo(true);
        var rows=(List<?>)result.get("items");
        assertThat(rows).hasSize(2);
        assertThat(rows).allSatisfy(row->assertThat(((Map<?,?>)row).get("available")).isEqualTo(-1));
        assertThat(isolated.reads.get()).isOne();
        org.assertj.core.api.Assertions.assertThatThrownBy(()->isolated.meta(1))
            .isInstanceOf(org.springframework.data.redis.RedisConnectionFailureException.class);
    }
    Domain.Hold giveToB(){
        publish(1);
        String p=pid(0),visit=book(a,1,p,key()).expect(200).id();
        join(b,2,p).expect(200);join(c,3,p).expect(200);
        call(a,"bookings/"+visit+"/cancel",of()).expect(200);
        return orders.getHold(active());
    }
    @Test void c07_confirmWaitingForLockCrossesDeadline() throws Exception {
        var h=giveToB();
        var started=new CountDownLatch(1);
        var pool=Executors.newSingleThreadExecutor();
        try{
            var response=tx.execute(s->{
                scheduleDb.lock(h.periodId());
                long deadline=scheduleDb.now()+600;
                db.update("update holds set expires=? where id=?",deadline,h.id());
                Future<Reply> pending=pool.submit(()->{started.countDown();return call(b,"holds/"+h.id()+"/confirm",of());});
                try {assertThat(started.await(3,TimeUnit.SECONDS)).isTrue();Thread.sleep(750);}
                catch(InterruptedException e){throw new AssertionError(e);}
                assertThat(pending.isDone()).isFalse();
                return pending;
            });
            response.get(10,TimeUnit.SECONDS).expect(409);
            dispatch.scan();
            assertThat(orders.getHold(active()).patientId()).isEqualTo(3);
        }finally{pool.shutdownNow();}
    }
    @Test void c09_committedConfirmationRetainsLocalHistoryWhenSenderRestarts(){
        var h=giveToB();
        db.update("update outbox set due=1,lease='lost' where kind='EXPIRE'");
        call(b,"holds/"+h.id()+"/confirm",of()).expect(200);
        dispatch.deliver();dispatch.deliver();
        assertThat(count("notice where kind='HELD'")).isOne();
        assertThat(count("notice where kind='CONFIRMED'")).isOne();
        assertThat(count("outbox where kind='EXPIRE' and status='SCAN' and expires="+h.expires())).isOne();
        var msg=new Domain.Expiry("replay",h.periodId(),h.slotId(),h.id(),h.expires());
        assertThat(transfer.expire(msg)).isFalse();
        assertThat(count("appointment where state='BOOKED'")).isOne();
    }
    @Test void c10_confirmFirstThenStopAndCloseAll(){
        var h=giveToB();
        call(b,"holds/"+h.id()+"/confirm",of()).expect(200);
        call(admin,"admin/shifts/"+shift()+"/stop",of("reason","停诊")).expect(200);
        dispatch.deliver();
        assertThat(count("slot where state!='CLOSED'")).isZero();
        assertThat(count("eligibility")).isZero();
        assertThat(count("notice where kind='STOP'")).isEqualTo(2);
        assertThat(count("appointment where state='BOOKED'")).isZero();
    }
    @Test void c10_concurrentConfirmAndStop() throws Exception {
        var h=giveToB();
        String stop="admin/shifts/"+shift()+"/stop";
        var results=race(List.of(()->call(b,"holds/"+h.id()+"/confirm",of()),()->call(admin,stop,of("reason","停诊"))));
        results.get(1).expect(200);
        assertThat(results.get(0).status()).isIn(200,409);
        assertThat(count("slot where state!='CLOSED'")).isZero();
        assertThat(count("eligibility")).isZero();
        assertThat(count("appointment where state='BOOKED'")).isZero();
    }
    @Test void a09_wxFailureRetriesWhileLocalNoticeRemainsUnique(){
        var h=giveToB();
        var wx=org.mockito.Mockito.mock(WeChat.class);
        wx.template="test-template";
        var fake=new Dispatch(scheduleDb,orders,dispatch.events,dispatch.users,transfer,
            new org.springframework.beans.factory.support.DefaultListableBeanFactory().getBeanProvider(RocketExpiry.class),wx);
        db.update("update account set openid='test-open' where id=2");
        try{
            dispatch.events.subscribe(h.queueId(),2,scheduleDb.now());
            org.mockito.Mockito.doThrow(new IllegalStateException()).doNothing().when(wx).send("test-open",h.expires());
            fake.deliver();
            assertThat(count("notice where kind='HELD'")).isOne();
            assertThat(count("outbox where kind='HELD' and retries=1")).isOne();
            db.update("update outbox set due=1 where kind='HELD'");
            fake.deliver();fake.deliver();
            org.mockito.Mockito.verify(wx,org.mockito.Mockito.times(2)).send("test-open",h.expires());
            assertThat(count("notice where kind='HELD'")).isOne();
            assertThat(count("subscription where state='SENT'")).isOne();
            assertThat(orders.getHold(h.id()).expires()).isEqualTo(h.expires());
        }finally{db.update("update account set openid=null where id=2");}
    }
    @Test void f10_adminReportsBacklogAndScans(){
        var h=giveToB();
        db.update("update holds set expires=1 where id=?",h.id());
        var s=call(admin,"admin/stats",null).expect(200);
        assertThat(Long.parseLong(s.get("overdueMs"))).isPositive();
        dispatch.scan();
        var after=call(admin,"admin/stats",null).expect(200);
        assertThat(after.get("overdueMs")).isEqualTo("0");
        assertThat(Long.parseLong(after.get("expiryQueries"))).isGreaterThan(Long.parseLong(s.get("expiryQueries")));
        assertThat(after.body()).containsKeys("pendingRequests","oldestPendingMs");
    }
    @Test void c06_failedOutboxRollsBackWholeReturn(){
        publish(1);var p=pid(0);
        String id=book(a,1,p,key()).expect(200).id();
        join(b,2,p).expect(200);
        db.execute("CREATE TRIGGER clinic_test_abort BEFORE INSERT ON outbox FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rollback test'");
        try {
            assertThat(call(a,"bookings/"+id+"/cancel",of()).status).isGreaterThanOrEqualTo(500);
            assertThat(count("appointment where state='BOOKED'")).isOne();
            assertThat(count("queue_entry where state='WAITING'")).isOne();
            assertThat(count("holds")).isZero();
        } finally {db.execute("DROP TRIGGER IF EXISTS clinic_test_abort");}
    }
}

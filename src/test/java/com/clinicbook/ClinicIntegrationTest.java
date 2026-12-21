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
        for(String table:List.of("notice","outbox","holds","queue_entry","appointment","eligibility","booking_request","slot","period","shifts"))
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
    Reply book(String who,int patient,String period,String request) {
        return call(who,"bookings",of("patient",patient,"period",period,"request",request));
    }
    static String key(){return UUID.randomUUID().toString();}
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
}

package com.clinicbook;

import org.apache.ibatis.annotations.*;
import java.util.*;
import com.clinicbook.Domain.Event;

@Mapper
interface EventMapper {
    @Insert("INSERT INTO outbox(id,kind,ref,patient_id,account_id,period_id,slot_id,expires,created) VALUES(#{id},#{kind},#{ref},#{patientId},#{accountId},#{periodId},#{slotId},#{expires},#{created})")
    void emit(Event e);
    @Insert("INSERT IGNORE INTO notice VALUES(#{id},#{patientId},#{periodId},#{kind},#{ref},#{expires},#{created})") void notifyLocal(Event e);
    @Select("SELECT * FROM outbox WHERE status='PENDING' AND due<=#{now} ORDER BY due,created LIMIT 100")
    List<Event> pending(long now);
    @Update("UPDATE outbox SET lease=#{lease},due=#{until} WHERE id=#{id} AND status='PENDING' AND due<=#{now}")
    int claim(String id,long now,long until,String lease);
    @Update("UPDATE outbox SET status=#{state},lease=NULL,due=#{due},retries=retries+#{inc} WHERE id=#{id} AND lease=#{lease}")
    int complete(String id,String lease,String state,long due,int inc);
    @Insert("INSERT INTO subscription VALUES(#{id},#{actor},'GRANTED',#{time}) ON DUPLICATE KEY UPDATE updated=updated")
    void subscribe(String id,long actor,long time);
    @Update("UPDATE subscription SET state=#{to},updated=#{now} WHERE queue_id=#{id} AND account_id=#{actor} AND state=#{from}")
    int subscription(String id,long actor,String from,String to,long now);
    @Select("SELECT status,kind,count(*) amount,max(retries) maxRetries,min(created) oldest FROM outbox GROUP BY status,kind")
    List<Map<String,Object>> stats();
    @Select("SELECT COALESCE(MIN(expires),#{now}) FROM holds WHERE state='HELD' AND expires<=#{now}")
    long oldestExpiry(long now);
}

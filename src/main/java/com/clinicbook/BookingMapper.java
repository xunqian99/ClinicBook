package com.clinicbook;

import org.apache.ibatis.annotations.*;
import static com.clinicbook.Domain.*;
import java.util.*;

@Mapper
interface BookingMapper {
    @Insert("INSERT INTO booking_request VALUES(#{id},#{accountId},#{patientId},#{periodId},#{slotId},'PENDING',#{created}) ON DUPLICATE KEY UPDATE id=id")
    void admit(Request r);
    @Select("SELECT * FROM booking_request WHERE id=#{id}") Request request(String id);
    @Select("SELECT * FROM booking_request WHERE id=#{id} FOR UPDATE") Request lockRequest(String id);
    @Update("UPDATE booking_request SET state=#{state} WHERE id=#{id} AND state='PENDING'") int finish(String id,String state);
    @Select("SELECT * FROM slot WHERE id=#{id} FOR UPDATE") Slot slot(long id);
    @Select("SELECT id FROM slot WHERE period_id=#{period} AND state='OPEN' ORDER BY id LIMIT 1 FOR UPDATE") Long first(long period);
    @Update("UPDATE slot SET state=#{state},ref=#{ref} WHERE id=#{id} AND state=#{oldState} AND ref <=> #{oldRef}")
    int transition(long id,String oldState,String oldRef,String state,String ref);
    @Select("SELECT ref FROM eligibility WHERE patient_id=#{patient} AND shift_id=#{shift}") String eligibility(long patient,long shift);
    @Insert("INSERT IGNORE INTO eligibility(patient_id,shift_id,ref,state) VALUES(#{patient},#{shift},#{ref},#{state})")
    int take(long patient,long shift,String ref,String state);
    @Update("UPDATE eligibility SET state=#{state},ref=#{ref} WHERE patient_id=#{patient} AND shift_id=#{shift} AND ref=#{old}")
    int change(long patient,long shift,String old,String ref,String state);
    @Delete("DELETE FROM eligibility WHERE patient_id=#{patient} AND shift_id=#{shift} AND ref=#{ref}")
    int release(long patient,long shift,String ref);
    @Insert("""
        INSERT INTO appointment VALUES(#{id},#{accountId},#{patientId},#{periodId},#{slotId},'BOOKED',#{source},#{created})
        """) void visit(Visit v);
    @Select("SELECT * FROM appointment WHERE id=#{id}") Visit visitById(String id);
    @Select("SELECT * FROM appointment WHERE source=#{ref}") Visit bySource(String ref);
    @Update("UPDATE appointment SET state=#{state} WHERE id=#{id} AND state='BOOKED'") int cancel(String id,String state);
    @Select("SELECT * FROM queue_entry WHERE id=#{id}") Entry entry(String id);
    @Select("SELECT * FROM queue_entry WHERE period_id=#{period} AND state='WAITING' ORDER BY seq LIMIT 1 FOR UPDATE")
    Entry head(long period);
    @Select("SELECT * FROM queue_entry WHERE period_id=#{period} AND state='WAITING' ORDER BY seq") List<Entry> waiting(long period);
    @Insert("INSERT INTO queue_entry VALUES(#{id},#{accountId},#{patientId},#{periodId},#{seq},'WAITING',#{created})") void enqueue(Entry e);
    @Update("UPDATE period SET last_seq=last_seq+1 WHERE id=#{id}") void increment(long id);
    @Update("UPDATE queue_entry SET state=#{state} WHERE id=#{id} AND state=#{old}") int setEntry(String id,String old,String state);
    @Insert("INSERT INTO holds VALUES(#{id},#{queueId},#{periodId},#{slotId},#{patientId},'HELD',#{expires},#{created})") void hold(Hold h);
    @Select("SELECT * FROM holds WHERE id=#{id}") Hold getHold(String id);
    @Update("UPDATE holds SET state=#{state} WHERE id=#{id} AND state='HELD'") int setHold(String id,String state);
    @Select("SELECT * FROM holds WHERE state='HELD' AND expires<=#{now} ORDER BY expires,id LIMIT 100")
    List<Hold> due(long now);
    @Select("SELECT * FROM appointment WHERE period_id=#{pid} AND state='BOOKED'") List<Visit> booked(long pid);
    @Select("SELECT * FROM holds WHERE period_id=#{pid} AND state='HELD'") List<Hold> held(long pid);
    @Update("UPDATE slot SET state='CLOSED',ref=NULL WHERE period_id=#{id} AND state='OPEN'") void closeUnused(long id);
    String DETAILS="p.starts,p.ends,p.cancels,p.closes,s.reason,d.name AS doctor,dept.name AS department ";
    String TABLES=" JOIN shifts s ON s.id=p.shift_id JOIN doctor d ON d.id=s.doctor_id JOIN department dept ON dept.id=d.department_id ";
    @Select("SELECT a.*,"+DETAILS+"FROM appointment a JOIN period p ON p.id=a.period_id"+TABLES+"WHERE a.patient_id=#{pid} ORDER BY a.created DESC")
    List<Map<String,Object>> visits(long pid);
    @Select("SELECT q.*,h.id AS holdId,h.expires,"+DETAILS+"FROM queue_entry q JOIN period p ON p.id=q.period_id"+TABLES+
        "LEFT JOIN holds h ON h.queue_id=q.id WHERE q.patient_id=#{pid} ORDER BY q.created DESC")
    List<Map<String,Object>> queues(long pid);
    @Select("SELECT n.*,h.state AS holdState,"+DETAILS+"FROM notice n JOIN period p ON p.id=n.period_id"+TABLES+
        "LEFT JOIN holds h ON n.kind='HELD' AND h.id=n.ref WHERE n.patient_id=#{pid} ORDER BY n.created DESC LIMIT 100")
    List<Map<String,Object>> notices(long pid);
}

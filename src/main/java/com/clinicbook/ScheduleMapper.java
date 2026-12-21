package com.clinicbook;

import org.apache.ibatis.annotations.*;
import java.util.*;
import static com.clinicbook.Domain.*;

@Mapper
interface ScheduleMapper {
    @Select("SELECT CAST(UNIX_TIMESTAMP(NOW(3))*1000 AS UNSIGNED)") long now();
    @Select("SELECT id FROM department") Set<Long> departmentIds();
    @Select("""
        SELECT DISTINCT s.day_key FROM shifts s JOIN doctor d ON d.id=s.doctor_id
        WHERE d.department_id=#{department} AND s.state!='DRAFT'
        """) Set<String> days(long department);
    @Select("SELECT COALESCE(MAX(id),0) FROM period") long lastPeriod();
    @Select("SELECT id,name FROM department ORDER BY id") List<Map<String,Object>> departments();
    @Select("SELECT id,name,department_id AS department FROM doctor ORDER BY id") List<Map<String,Object>> doctors();
    @Insert("INSERT INTO department(name) VALUES(#{name})") void addDept(String name);
    @Insert("INSERT INTO doctor(department_id,name) VALUES(#{department},#{name})") void addDoctor(long department,String name);
    @Select("SELECT department_id FROM doctor WHERE id=#{id} FOR UPDATE") Long lockDoctor(long id);
    @Select("SELECT * FROM shifts WHERE id=#{id} FOR UPDATE") Map<String,Object> shift(long id);
    @Select("SELECT s.*,d.name doctor,d.department_id department FROM shifts s JOIN doctor d ON d.id=s.doctor_id ORDER BY s.id DESC LIMIT 200")
    List<Map<String,Object>> shifts();
    @Select("""
        SELECT p.id,p.starts,p.ends,p.opens,p.closes,p.cancels,p.capacity,
          (SELECT COUNT(*) FROM slot WHERE period_id=p.id AND state='BOOKED') booked,
          (SELECT COUNT(*) FROM slot WHERE period_id=p.id AND state='HELD') held,
          (SELECT COUNT(*) FROM queue_entry WHERE period_id=p.id AND state='WAITING') waiting
        FROM period p WHERE p.shift_id=#{id} ORDER BY p.starts
        """) List<Map<String,Object>> summary(long id);
    @Insert("INSERT INTO shifts(doctor_id,day_key,half_day) VALUES(#{doc},#{date},#{half})") void draft(long doc,String date,String half);
    @Select("SELECT LAST_INSERT_ID()") long lastId();
    @Insert("INSERT INTO period(shift_id,starts,ends,opens,closes,cancels,capacity) VALUES(#{shift},#{w.starts},#{w.ends},#{w.opens},#{w.closes},#{w.cancels},#{w.capacity})")
    void addPeriod(long shift,Window w);
    @Delete("DELETE FROM period WHERE shift_id=#{id}") void clearPeriods(long id);
    @Update("UPDATE shifts SET doctor_id=#{doc},day_key=#{date},half_day=#{half} WHERE id=#{id} AND state='DRAFT'")
    int edit(long id,long doc,String date,String half);
    @Select("SELECT count(*) FROM shifts WHERE doctor_id=#{doc} AND day_key=#{date} AND half_day=#{half} AND state='PUBLISHED'")
    int overlap(long doc,String date,String half);
    @Update("UPDATE shifts SET state=#{state},reason=#{reason} WHERE id=#{id}") void status(long id,String state,String reason);
    @Update("UPDATE period SET state=#{state} WHERE shift_id=#{id}") void periodState(long id,String state);
    @Select("SELECT * FROM period WHERE shift_id=#{id} ORDER BY id FOR UPDATE") List<Period> periods(long id);
    @Select("SELECT * FROM period WHERE id=#{id} FOR UPDATE") Period lock(long id);
    @Select("SELECT * FROM period WHERE id=#{id}") Period period(long id);
    @Insert("<script>INSERT INTO slot(period_id) VALUES <foreach collection='ids' item='i' separator=','>(#{i})</foreach></script>")
    void createSlots(List<Long> ids);
    @Select("SELECT id FROM slot WHERE period_id=#{id} AND state='OPEN' ORDER BY id") List<String> available(long id);
    @Select("""
        SELECT p.id AS periodId,s.id AS shiftId,s.day_key AS dayKey,d.name doctor,d.department_id department,p.starts,p.ends,p.opens,
        p.closes,p.cancels,p.capacity,s.state,s.reason FROM period p JOIN shifts s ON s.id=p.shift_id
        JOIN doctor d ON d.id=s.doctor_id WHERE d.department_id=#{department} AND s.day_key BETWEEN #{first} AND #{last}
        AND s.state!='DRAFT' ORDER BY p.starts,p.id
        """) List<Map<String,Object>> schedule(long department,String first,String last);
    @Select("""
        SELECT DISTINCT d.department_id department,s.day_key dayKey FROM period p JOIN shifts s ON s.id=p.shift_id
        JOIN doctor d ON d.id=s.doctor_id WHERE p.state='PUBLISHED' AND p.opens BETWEEN #{from} AND #{to}
        """) List<Map<String,Object>> warm(long from,long to);
    @Select("SELECT id FROM period WHERE state='PUBLISHED' AND closes<=#{now} ORDER BY closes LIMIT 100") List<Long> duePeriods(long now);
    @Update("UPDATE period SET state='ENDED' WHERE id=#{id}") void end(long id);
}

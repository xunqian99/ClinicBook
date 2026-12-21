package com.clinicbook;

import org.apache.ibatis.annotations.*;
import java.util.*;
import static com.clinicbook.Domain.*;

@Mapper
interface IdentityMapper {
    @Select("SELECT id,admin FROM account WHERE phone=#{phone}") Actor phone(String phone);
    @Insert("INSERT IGNORE INTO account(openid) VALUES(#{open})") void createWechat(String open);
    @Select("SELECT id,admin FROM account WHERE openid=#{open}") Actor wechat(String open);
    @Select("SELECT openid FROM account WHERE id=#{id}") String openid(long id);
    @Select("SELECT count(*) FROM binding WHERE account_id=#{account} AND patient_id=#{patient}") int bound(long account,long patient);
    @Select("SELECT owner FROM patient WHERE id=#{patient}") Long owner(long patient);
    @Select("SELECT p.id,p.label,p.owner FROM patient p JOIN binding b ON b.patient_id=p.id WHERE b.account_id=#{id} ORDER BY p.id")
    List<Map<String,Object>> patients(long id);
    @Select("SELECT account_id FROM binding WHERE patient_id=#{patient} ORDER BY account_id") List<Long> delegates(long patient);
    @Insert("INSERT IGNORE INTO binding(account_id,patient_id) VALUES(#{account},#{patient})") void bind(long account,long patient);
    @Delete("DELETE FROM binding WHERE patient_id=#{patient} AND account_id=#{account}") void revoke(long account,long patient);
}

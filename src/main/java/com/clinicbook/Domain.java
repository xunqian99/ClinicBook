package com.clinicbook;

import java.util.UUID;
import java.time.*;

final class Domain {
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    static String id(){return UUID.randomUUID().toString();}
    static ZonedDateTime local(long t){return Instant.ofEpochMilli(t).atZone(ZONE);}
    static void check(boolean ok,String code){if(!ok)throw new Failure(409,code);}
    static void require(boolean ok,String code){if(!ok)throw new Failure(400,code);}
    static void permit(boolean ok){if(!ok)throw new Failure(403,"FORBIDDEN");}
    static <T> T found(T value){if(value==null)throw new Failure(404,"NOT_FOUND");return value;}
    static class Failure extends RuntimeException {
        final int status;
        Failure(int status,String code){super(code);this.status=status;}
    }
    record Actor(long id,boolean admin){}
    record Period(long id,long shiftId,long starts,long ends,long opens,long closes,long cancels,int capacity,String state,long lastSeq){
        boolean active(long now){return state.equals("PUBLISHED")&&opens<=now&&now<closes;}
    }
    record Request(String id,long accountId,long patientId,long periodId,long slotId,String state,long created){}
    record Slot(long id,long periodId,String state,String ref){}
    record Entry(String id,long accountId,long patientId,long periodId,long seq,String state,long created){}
    record Hold(String id,String queueId,long periodId,long slotId,long patientId,String state,long expires,long created){}
    record Visit(String id,long accountId,long patientId,long periodId,long slotId,String state,String source,long created){}
    record Event(String id,String kind,String ref,long patientId,long accountId,long periodId,long slotId,long expires,
                 long created,String status,long due,String lease,int retries){}
    record Window(long starts,long ends,long opens,long closes,long cancels,int capacity){}
    record Draft(long doctorId,java.util.List<Window> periods){}
    record ShiftSnapshot(long department,String day,java.util.List<Period> periods){}
    record Booking(long patient,long period,String request){}
    record Receipt(String id,String state){}
    record Ticket(long patient,long period){}
    record Expiry(String eventId,long period,long slot,String hold,long expires){}
}

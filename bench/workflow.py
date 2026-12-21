from common import *

if __name__=="__main__":
    sid,ps,date=publish(1,2)
    p=ps[0]
    a,b,c,f=(login(i) for i in (1,2,3,4))
    booking=book(a,1,p)
    join(b,2,p)
    join(c,3,p)
    api(f"bookings/{booking}/cancel",{},f,1)
    h=held(2,p)
    assert h and "expires" in h,h
    limit=h['expires']+45000
    while ts()<limit:
        second=held(3,p)
        if second:break
        time.sleep(.25)
    assert second, "Timeout waiting for next offer"
    result=api("holds/"+second['holdId']+"/confirm",{},c,1)
    assert result["state"]=="BOOKED"
    assert api("holds/"+second['holdId']+"/confirm",{},c)["id"]==result["id"]
    assert api("holds/"+h['holdId']+"/confirm",{},b,0,(409,))["error"]=="HOLD_INVALID"
    print("verified clinic workflow",date,ps,h['holdId'],second['holdId'],result["state"])
    print(sql(f"select h.state,h.created,h.expires,o.status,o.retries from holds h join outbox o on h.id=o.ref and o.kind='EXPIRE' where h.period_id={p} order by h.created"))
    cleanup(sid)

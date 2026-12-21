"""Use a cold date, then sell the sole slot. Requires the same local nodes as load.py."""
from common import *
from load import run,DEST

def queries(admin):
    return sum(api("admin/stats",token=admin,node=k)["scheduleQueries"] for k in range(len(PORTS)))

def main():
    setup_users(100)
    for i in range(1,4):
        admin=login(0)
        sid,periods,date=publish(1,prime=False)
        p=periods[0]
        path="schedule?department=1&date="+date
        before=queries(admin)
        cold=run(f"cold-100-{i}",[(PORTS[k%len(PORTS)],1,"-",p) for k in range(100)],path,40,burst=True)
        after=queries(admin)
        assert len(cold)==100 and all(r[2]==200 for r in cold)
        assert after-before==1
        with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
            tokens=list(pool.map(login,range(1000,1100)))
        rows=run(f"sole-100-{i}",[(PORTS[k%len(PORTS)],1000+k,tokens[k],p) for k in range(100)],"bookings",40,True)
        accepted=sum(x[2]==200 for x in rows)
        rejected=sum(x[2]==409 for x in rows)
        count=int(sql(f"select count(*) from appointment where period_id={p} and state='BOOKED'"))
        free=next(x["available"] for x in api(path)["items"] if x["periodId"]==p)
        assert len(rows)==100 and accepted==count==1 and rejected==99 and free==0
        assert max(r[3] for r in cold)==max(r[3] for r in rows)==100
        assert queries(admin)==after
        result=dict(round=i,clients=100,rebuilds=after-before,booked=count,rejected=rejected,free=free,
            cold=summarize(r[1] for r in cold),sole=summarize(r[1] for r in rows))
        print(json.dumps(result),flush=True)
        with (DEST/"edge.jsonl").open("a",encoding="utf-8") as f:f.write(json.dumps(result)+"\n")
        cleanup(sid)
if __name__=="__main__":main()

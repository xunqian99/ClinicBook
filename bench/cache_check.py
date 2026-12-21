"""Reproducible local-only calendar/cache scenarios. Never stops a service or flushes Redis."""
from common import *
from collections import Counter
from urllib.parse import urlsplit, parse_qs
import csv, gzip, sys, threading, xml.etree.ElementTree as ET

if (DB!="clinicbook_cachetest" or PORTS!=[18141,18142] or os.getenv("CLINIC_REDIS_PORT")!="16481"
        or os.getenv("CLINIC_REDIS_DB","0")!="0" or not __debug__):
    raise RuntimeError("Use the two isolated local cache test nodes and database described in docs/cache.md")
OUT=Path(os.getenv("CLINIC_CACHE_RESULTS",ROOT/"local-results"/"cache")).resolve()
OUT.mkdir(exist_ok=True,parents=True)
ZONE=datetime.timezone(datetime.timedelta(hours=8))
BASE=datetime.datetime.now(ZONE).date()+datetime.timedelta(days=1)
def day(i):
    return str(BASE+datetime.timedelta(days=i))

def path(dept,i,span=1):
    return f"schedule?department={dept}&date={day(i)}&days={span}"

def key(dept,i):
    return f"cb:calendar:{dept}:{day(i)}"

def redis(commands):
    result=subprocess.run(["redis-cli","-h","127.0.0.1","-p","16481","--raw"],
        input="\n".join(commands)+"\n",text=True,capture_output=True,check=True)
    return result.stdout.strip().splitlines()

def check(data,dept,date,span,empty=False,offline=False):
    assert data["degraded"]==offline
    rows=data["items"]
    if empty:
        assert rows==[]
        return
    assert len(rows)==span
    for i,row in enumerate(rows):
        assert row["department"]==dept and row["state"]=="PUBLISHED"
        assert row["available"]==(-1 if offline else 3)
        assert datetime.datetime.fromtimestamp(row["starts"]/1000,ZONE).date()==date+datetime.timedelta(days=i)

def seed():
    assert sql("select count(*) from shifts")=="0" and redis(["DBSIZE"])==["0"]
    assert all(api("catalog",node=k)["demo"] for k in (0,1))
    admin=login(0)
    for dept in range(1,4):
        for i in range(35):
            start=int(datetime.datetime.fromisoformat(day(i)+"T09:00:00+08:00").timestamp()*1000)
            window=dict(starts=start,ends=start+1800000,opens=ts()-60000,closes=start-1800000,cancels=start,capacity=3)
            sid=api("admin/shifts",dict(doctorId=dept,periods=[window]),admin)["id"]
            api(f"admin/shifts/{sid}/publish",{},admin)
    api("auth/logout",{},admin)
    assert sql("select count(*) from shifts where state='PUBLISHED'")=="105"
    warm()

def warm():
    for d in range(1,4):
        for i in range(35):
            check(api(path(d,i),node=i%2),d,datetime.date.fromisoformat(day(i)),1)
    check(api(path(1,0,7)),1,BASE,7)

def ttl():
    days=[key(d,i) for d in range(1,4) for i in range(35)]
    ids=sql("select id from period where state='PUBLISHED' order by id").splitlines()
    assert len(ids)==len(days)
    expiries={}
    for name,keys in [("calendar",days),("ready",["cb:ready:"+i for i in ids]),("free",["cb:free:"+i for i in ids])]:
        expiries[name]=list(map(int,redis(["PTTL "+k for k in keys])))
        assert min(expiries[name])>0 and max(expiries[name])-min(expiries[name])>10000
    assert all(9000<free-ready<11000 for ready,free in zip(expiries["ready"],expiries["free"]))
    print("TTL (ms)",{k:(min(v),max(v)) for k,v in expiries.items()})
    (OUT/"ttl.json").write_text(json.dumps(expiries))

def expire(keys):
    sec,micro=map(int,redis(["TIME"]))
    when=sec*1000+micro//1000+400
    assert redis([f"PEXPIREAT {k} {when}" for k in keys])==["1"]*len(keys)
    time.sleep(.5)
    assert redis(["EXISTS "+k for k in keys])==["0"]*len(keys)
    return when

def counters(token):
    nodes=[api("admin/stats",token=token,node=i) for i in (0,1)]
    digest=sql(f"""select coalesce(sum(if(digest_text like 'SELECT %periodId%',count_star,0)),0),
        coalesce(sum(if(digest_text like 'SELECT DISTINCT%day_key%FROM %shifts%'
            or digest_text='SELECT `id` FROM `department`'
            or digest_text like 'SELECT COALESCE%MAX%FROM `period`',count_star,0)),0),
        coalesce(sum(if(digest_text='SELECT * FROM `period` WHERE `id` = ?',count_star,0)),0)
        from performance_schema.events_statements_summary_by_digest where schema_name='{DB}'""")
    return nodes,list(map(int,digest.split()))

def delta(before,after):
    nodes,sql1=after
    old,sql0=before
    values={k:sum(n["cache"][k]-o["cache"][k] for o,n in zip(old,nodes))
        for k in ("indexQueries","periodQueries","inventoryRebuilds","coalescedLoads","rejectedLoads","degradedRequests")}
    assert all(n["cache"]["peakLoads"]<=n["cache"]["maxLoads"] for n in nodes)
    return dict(perNode=[n["scheduleQueries"]-o["scheduleQueries"] for o,n in zip(old,nodes)],
        mysql=[b-a for a,b in zip(sql0,sql1)],peakLoads=[n["cache"]["peakLoads"] for n in nodes],**values)

def run(label,requests,token,rnd,evict=False):
    name=label+"-"+str(rnd)
    keys={key(d,j) for d,i,span in requests for j in range(i,i+span)}
    cold=label=="emptyCold"
    expiry=expire(["cb:departments","cb:days:1","cb:days:2","cb:days:3"]) if cold else (expire(keys) if evict else None)
    plan=ET.parse(ROOT/"clinic.jmx")
    plan.find(".//SyncTimer").set("enabled","true")
    plan.find(".//HTTPSamplerProxy/elementProp/collectionProp")[:]=[]
    plan.find(".//stringProp[@name='variableNames']").text="port,dept,date,span"
    plan.find(".//stringProp[@name='HTTPSampler.path']").text="/api/schedule?department=${dept}&date=${date}&days=${span}"
    plan.write(OUT/"check.jmx",encoding="utf-8",xml_declaration=True)
    (OUT/"cases.csv").write_text("".join(f"{PORTS[k%2]},{d},{day(i)},{span}\n" for k,(d,i,span) in enumerate(requests)))
    jm=Path(os.environ["JMETER_HOME"])/"bin"/"ApacheJMeter.jar"
    args=["java","-Xms64m","-Xmx300m","-XX:ActiveProcessorCount=4","-Dfile.encoding=UTF-8","-jar",str(jm),
        "-n","-t","check.jmx","-l",name+".jtl","-j",name+".log","-Jusers=100","-Jinputs=cases.csv","-Jlabel="+name,
        "-Jseconds=35","-Jmethod=GET","-Jloops=1","-Jjmeter.save.saveservice.output_format=xml",
        "-Jjmeter.save.saveservice.response_data=true","-Jjmeter.save.saveservice.thread_counts=true",
        "-Jjmeter.save.saveservice.url=true"]
    before=counters(token)
    subprocess.run(args,cwd=OUT,capture_output=True,timeout=60,check=True)
    stats=delta(before,counters(token))
    rows=[]
    actual=Counter()
    for sample in ET.parse(OUT/(name+".jtl")).getroot():
        attrs=sample.attrib
        url=urlsplit(sample.findtext("java.net.URL"))
        q=parse_qs(url.query)
        dept,date,span=int(q["department"][0]),datetime.date.fromisoformat(q["date"][0]),int(q["days"][0])
        actual[(url.port,dept,(date-BASE).days,span)]+=1
        assert attrs["rc"]=="200" and int(attrs["ts"])>(expiry or 0)
        check(json.loads(sample.findtext("responseData")),dept,date,span,label.startswith(("empty","noDepartment")))
        rows.append((attrs["ts"],int(attrs["t"]),attrs["rc"],int(attrs["na"]),url.port,dept,date,span))
    assert actual==Counter((PORTS[i%2],*args) for i,args in enumerate(requests))
    assert len(rows)==100 and max(row[3] for row in rows)==100
    with gzip.open(OUT/(name+".csv.gz"),"wt",encoding="utf8",newline="") as f:
        writer=csv.writer(f)
        writer.writerow(["timeStamp","elapsed","status","activeThreads","port","department","date","days"])
        writer.writerows(rows)
    stats.update(case=label,round=rnd,clients=100,keys=len(keys),expiresAt=expiry,ok=len(rows),**summarize([r[1] for r in rows]))
    print(json.dumps(stats),flush=True)
    with (OUT/"checks.jsonl").open("a") as f:
        f.write(json.dumps(stats)+"\n")
    assert not stats["rejectedLoads"] and not stats["degradedRequests"] and not stats["inventoryRebuilds"]
    if cold:
        assert stats["indexQueries"]==4
    reads=sum(stats["perNode"])
    if evict:
        weeks={(d,(BASE+datetime.timedelta(days=i)).isocalendar()[:2])
               for d,start,span in requests for i in range(start,start+span)}
        assert reads==len(weeks)
    else:
        assert reads==0

def suite():
    if (OUT/"checks.jsonl").exists():
        raise FileExistsError("Choose a new CLINIC_CACHE_RESULTS directory")
    token=login(0)
    multi=[(1+i//35,i%35,1) for i in range(100)]
    for rnd in range(1,4):
        warm()
        run("warm100",multi,token,rnd)
        run("hot1",[(1,0,1)]*100,token,rnd,True)
        run("many100",multi,token,rnd,True)
        run("week35",[(1,i%5*7,7) for i in range(100)],token,rnd,True)
        run("empty1",[(1,50+rnd,1)]*100,token,rnd)
        run("empty1again",[(1,50+rnd,1)]*100,token,rnd)
        run("empty100",[(1+i%3,100*rnd+i//3,1) for i in range(100)],token,rnd)
    for rnd in range(1,4):
        for label in ("noDepartment","noDepartmentAgain"):
            run(label,[(500+rnd,0,1)]*100,token,rnd)
    api("auth/logout",{},token)

def cold_indexes():
    token=login(0)
    warm()
    for rnd in range(1,4):
        run("emptyCold",[(1+i%3,100*rnd+i//3,1) for i in range(100)],token,rnd)
    api("auth/logout",{},token)

def batch(fn):
    gate=threading.Barrier(10)
    def one(i):
        gate.wait(timeout=10)
        start=time.perf_counter()
        status=fn(i%2)
        return status,round((time.perf_counter()-start)*1000)
    with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
        rows=list(pool.map(one,range(10)))
    return dict(statuses=dict(Counter(s for s,_ in rows)),latencyMs=[t for _,t in rows])

def rejected(endpoint,patient,period,node,token,status):
    body=dict(patient=patient,period=period,request=uuid.uuid4().hex)
    data=api(endpoint,body,token,node=node,allow=(status,))
    assert data["error"]==("NOT_FOUND" if status==404 else "UNAVAILABLE")
    return status

def missing():
    admin,token=login(0),login(1)
    assert int(sql("select max(id) from period"))<6001
    rows=[]
    for rnd in range(3):
        before=counters(admin)
        stats=batch(lambda node:rejected("bookings",1,6001,node,token,404))
        stats.update(delta(before,counters(admin)))
        assert stats["periodQueries"]==0 and stats["indexQueries"]<=1
        assert redis(["EXISTS cb:meta:6001"])==["0"]
        rows.append(stats)
    assert sql("select count(*) from appointment")=="0"
    api("auth/logout",{},token)
    api("auth/logout",{},admin)
    (OUT/"missingPeriod.json").write_text(json.dumps(rows,indent=2))
    print(rows)

def outage():
    # The operator controls the separate Redis process. Do not persist the test login.
    token=login(1)
    pid=api(path(1,0))["items"][0]["periodId"]
    def count():
        return sql("select (select count(*) from appointment),(select count(*) from queue_entry),(select count(*) from booking_request)")
    def read(node,offline=False,span=1):
        check(api(path(1,0,span),node=node),1,BASE,span,offline=offline)
        return 200
    before=count()
    results={"ready":batch(read)}
    input("Stop ONLY the isolated Redis on 16481, then press Enter. ")
    results["offlineDay"]=batch(lambda n:read(n,True))
    results["offlineWeek"]=batch(lambda n:read(n,True,7))
    for op in ("bookings","waitlist"):
        results[op]=batch(lambda n:rejected(op,1,pid,n,token,503))
    assert before==count()
    print(results,flush=True)
    input("Restart the isolated Redis on 16481, then press Enter. ")
    results["resumeSignalMs"]=ts()
    for _ in range(30):
        time.sleep(1)
        if all(not api(path(1,0),node=n)["degraded"] for n in (0,1)):
            break
    else:
        raise TimeoutError("Both nodes must recover before recording a recovery time")
    results["bothNodesReadyMs"]=ts()
    results["recovered"]=batch(read)
    results["recoveredWeek"]=batch(lambda n:read(n,False,7))
    assert before==count()
    (OUT/"outage.json").write_text(json.dumps(results,indent=2))
    print(results)

if __name__=="__main__":
    if sys.argv[1:]==["seed"]:
        seed()
        ttl()
    elif sys.argv[1:]==["warm"]:
        warm()
        ttl()
    elif sys.argv[1:]==["run"]:
        suite()
    elif sys.argv[1:]==["cold"]:
        cold_indexes()
    elif sys.argv[1:]==["missing"]:
        missing()
    elif sys.argv[1:]==["outage"]:
        outage()
    else:
        raise SystemExit("usage: cache_check.py seed|warm|run|cold|missing|outage")

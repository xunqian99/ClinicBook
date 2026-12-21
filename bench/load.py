from common import *
import csv,tempfile,sys,gzip,statistics,xml.etree.ElementTree as ET

JM=Path(os.environ.get("JMETER_HOME","D:/develop/apache-jmeter-5.6.3"))/"bin"/"ApacheJMeter.jar"
DEST=ROOT/("smoke-results" if "smoke" in sys.argv else "results")
DEST.mkdir(exist_ok=True)
def run(label,inputs,path,seconds=90,write=False):
    with tempfile.TemporaryDirectory(prefix="clinic-jm-") as temp:
        tmp=Path(temp)
        source=tmp/"clients.csv"
        source.write_text("\n".join(",".join(map(str,x)) for x in inputs)+"\n",encoding="utf-8")
        plan=ET.parse(ROOT/"clinic.jmx")
        if write:
            plan.find(".//SyncTimer").set("enabled","true")
        else:
            plan.find(".//HTTPSamplerProxy/elementProp/collectionProp")[:] = []
        plan.write(tmp/"run.jmx",encoding="utf-8",xml_declaration=True)
        cmd=["java","-Xms80m","-Xmx300m","-XX:ActiveProcessorCount=4","-Dfile.encoding=UTF-8","-jar",str(JM),
          "-n","-t","run.jmx","-l","out.jtl","-j","run.log",f"-Jusers={len(inputs)}",f"-Jinputs={source.as_posix()}",
          f"-Jpath=/api/{path}",f"-Jlabel={label}",f"-Jseconds={seconds}","-Jmethod="+("POST" if write else "GET"),
          "-Jloops="+("1" if write else "-1"),"-Jsummariser.interval=30","-Jjmeter.save.saveservice.output_format=csv"]
        try:
            proc=subprocess.run(cmd,cwd=temp,capture_output=True,timeout=seconds+70)
            if proc.returncode!=0:raise RuntimeError(proc.stdout[-500:])
            with (tmp/"out.jtl").open(encoding="utf-8") as f:
                rows=[tuple(int(r[x]) for x in ("timeStamp","elapsed","responseCode","allThreads")) for r in csv.DictReader(f)]
            if not rows:raise ValueError("no samples")
        except Exception:
            print((tmp/"run.log").read_text(encoding="utf-8",errors="replace")[-4300:]); raise
    with gzip.open(DEST/(label+".csv.gz"),"wt",encoding="utf-8",newline="") as f:
        wr=csv.writer(f);wr.writerow(["timeStamp","elapsed","responseCode","allThreads"]);wr.writerows(rows)
    return rows

def info(row):
    print(json.dumps(row,ensure_ascii=False),flush=True)
    with (DEST/"runs.jsonl").open("a",encoding="utf-8") as f: f.write(json.dumps(row)+"\n")

def schedule(warm,measure,iterations,users):
    sid,ps,date=publish(10,6)
    def readqueries():
        admin=login(0)
        return sum(api("admin/stats",None,admin,node)["scheduleQueries"] for node in range(len(PORTS)))
    for i in range(1,iterations+1):
        for n in users:
            for variant in (["db","cache"] if i%2 else ["cache","db"]):
                base=variant=="db"
                name=f"schedule-{n}-{variant}-{i}"
                start=readqueries()
                rows=run(name,[(PORTS[k%len(PORTS)],1,"-",ps[0]) for k in range(n)],
                    f"schedule?department=1&date={date}&baseline={str(base).lower()}",warm+measure)
                queryDelta=readqueries()-start
                t=min(x[0] for x in rows)+warm*1000
                sample=[r for r in rows if t<=r[0]<t+measure*1000]
                good=[r[1] for r in sample if r[2]==200]
                result=dict(label=name,clients=n,peak=max(x[3] for x in sample),warmup=warm,seconds=measure,
                    total=len(rows),sample=len(sample),errors=len(sample)-len(good),rps=round(len(good)/measure,2),
                    queriesIncludingWarmup=queryDelta,**summarize(good))
                info(result)
                assert len(good)==len(sample) and good and result["peak"]==n
    cleanup(sid)
def booking(iterations,users):
    setup_users(max(users))
    for i in range(1,iterations+1):
        for n in users:
            for variant in (["db","lua"] if i%2 else ["lua","db"]):
                sid,ps,date=publish(10)
                with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:tokens=list(pool.map(login,range(1000,1000+n)))
                label=f"booking-{n}-{variant}-{i}"
                rows=run(label,[(PORTS[k%len(PORTS)],1000+k,tokens[k],ps[0]) for k in range(n)],
                  "bookings?baseline="+str(variant=="db").lower(),30,True)
                duration=max(x[0]+x[1] for x in rows)-min(x[0] for x in rows)
                success=[r[1] for r in rows if r[2]==200]
                rejects=[r[1] for r in rows if r[2]==409]
                p=ps[0]
                counts=list(map(int,sql(f"select count(*),count(distinct patient_id),count(distinct slot_id) from appointment where state='BOOKED' and period_id={p}").split()))
                accepted=int(sql(f"select count(*) from booking_request where period_id={p}"))
                state=api("schedule?department=1&date="+date)["items"][0]
                result=dict(label=label,clients=n,peak=max(x[3] for x in rows),total=len(rows),booked=counts[0],rejected=len(rejects),
                    durationMs=duration,bookedPerSecond=round(counts[0]*1000/max(1,duration),2),admissions=accepted,availability=state["available"],
                    errors=len(rows)-len(success)-len(rejects),success=summarize(success),refused=summarize(rejects),**summarize([r[1] for r in rows]))
                info(result)
                assert counts==[10]*3 and len(success)==10 and len(rejects)==n-10 and len(rows)==n and state["available"]==0
                cleanup(sid)
if __name__=="__main__":
    if sys.argv[1]=="smoke":schedule(1,3,1,[10]);booking(1,[10,50])
    if sys.argv[1]=="read":schedule(30,60,3,[10,50,100])
    if sys.argv[1]=="write":booking(3,[10,50,100])

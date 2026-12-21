"""Two isolated local JVMs. Use only with disposable demo data and a private RocketMQ group."""
from common import *
from load import run, DEST
import re, sys, tempfile, contextlib

JAR=Path(os.getenv("CLINIC_JAR",ROOT.parent/"target"/"clinicbook-0.1.0.jar")).resolve()
INTERVAL=int(os.getenv("CLINIC_SCAN_MS","5000"))
HOLD=int(os.getenv("CLINIC_HOLD_MS","6500"))
def until(fn,timeout):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        match=fn()
        if match:return match
        time.sleep(.1)
    raise TimeoutError(str(fn))

class Nodes:
    def __init__(self,mode):
        self.mode=mode
        self.processes=[]
        self.logs=[]
    def stop(self):
        for p in self.processes:
            if p.poll() is None:p.terminate()
        for p in self.processes:p.wait(timeout=20)
        self.processes=[]
    def start(self,folder,jobs=True):
        for port in PORTS:
            log=Path(folder)/f"node-{port}-{len(self.logs)}.log"
            self.logs.append(log)
            env=dict(os.environ,CLINIC_PORT=str(port),CLINIC_BIND="127.0.0.1",CLINIC_DB_HOST="127.0.0.1",
                     CLINIC_DB=DB,CLINIC_DB_PORT=str(DBPORT),CLINIC_REDIS_HOST="127.0.0.1",
                     CLINIC_MQ=str(self.mode!="scan").lower(),CLINIC_JOBS=str(jobs).lower(),
                     CLINIC_BENCH="true",CLINIC_DEMO="true",CLINIC_HOLD_MS=str(HOLD),CLINIC_SCAN_MS=str(INTERVAL),
                     SPRING_SQL_INIT_DATA_LOCATIONS="classpath:demo.sql",WX_SECRET="",WX_HOLD_TEMPLATE="",WX_APPID="")
            with log.open("wb") as f:
                self.processes.append(subprocess.Popen(["java","-XX:ActiveProcessorCount=4","-Xms100m","-Xmx320m",
                    "-Dfile.encoding=UTF-8",f"-Duser.home={folder}/home{port}","-jar",str(JAR)],
                    stdout=f,stderr=subprocess.STDOUT,env=env))
        def ready():
            for i,p in enumerate(self.processes):
                if p.poll() is not None:raise RuntimeError(f"JVM failed on {PORTS[i]}")
                try:api("catalog",node=i)
                except (OSError,ValueError):return False
            return True
        until(ready,90)
    def observations(self,ids):
        observed={}
        for path in self.logs:
            raw=path.read_text(encoding="utf-8",errors="replace")
            for ref,t,source in re.findall(r"Expiry committed hold=(\S+) observedMs=(\d+) source=(\w+)",raw):
                if ref in ids:
                    assert ref not in observed, "double release"
                    observed[ref]=(int(t),source)
        return observed if len(observed)==len(ids) else None

def stats():
    admin=login(0)
    return sum(api("admin/stats",token=admin,node=i)["expiryQueries"] for i in range(len(PORTS)))
def selects():
    return int(sql("select coalesce(sum(count_star),0) from performance_schema.events_statements_summary_by_digest "
        f"where schema_name='{DB}' and digest_text like 'SELECT%' and digest_text not like '%events_statements_summary%'"))
def parallel(op,ids):
    with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
        return list(pool.map(op,ids))
def save(row):
    print(json.dumps(row),flush=True)
    with (DEST/"expiry.jsonl").open("a",encoding="utf-8") as f:f.write(json.dumps(row)+"\n")

def check_round(nodes,folder,n,i,interrupt=False):
    label=f"expiry-{n}-{nodes.mode}-{i}"
    sid,periods,_=publish(n)
    p=periods[0]
    actors=range(1000,1000+3*n)
    tokens=dict(zip(actors,parallel(login,actors)))
    visits=parallel(lambda k:book(tokens[k],k,p,k%len(PORTS)),actors[:n])
    for batch in [actors[n:2*n],actors[2*n:]]:
        parallel(lambda k:join(tokens[k],k,p),batch)
    q0=stats()
    sql0=selects()
    t0=ts()
    rows=run(label,[(PORTS[k%len(PORTS)],k,tokens[k],v) for k,v in zip(actors,visits)],"bookings/${period}/cancel",40,True)
    assert len(rows)==n and all(x[2]==200 for x in rows)
    first=sql(f"select h.id,h.expires from holds h join queue_entry q on h.queue_id=q.id where h.period_id={p} and q.seq<={n}").splitlines()
    deadline={k:int(t) for k,t in (s.split() for s in first)}
    assert len(deadline)==n
    extra={}
    if interrupt:
        def sent():
            return int(sql(f"select count(*) from outbox where period_id={p} and kind='EXPIRE' and status='SENT'"))==n
        until(sent,10)
        assert ts()<min(deadline.values())
        nodes.stop()
        assert ts()<min(deadline.values())
        time.sleep(max(0,(max(deadline.values())+3000-ts())/1000))
        restart=ts()
        nodes.start(folder,jobs=nodes.mode!="brokerOnly")
        extra.update(restartMs=restart,outagePastLastExpiryMs=restart-max(deadline.values()),jobsOnRestart=nodes.mode!="brokerOnly")
    observed=until(lambda:nodes.observations(deadline),240 if interrupt else 90)
    t1=ts()
    count=selects()-sql0
    scanQueries=stats()-q0 if not interrupt else None
    # First N entrants must be expired, next N must now each hold one of the N distinct slots.
    checks=sql(f"""select count(*),count(distinct h2.patient_id),count(distinct h2.slot_id),count(distinct q2.seq)
        from holds h1 join holds h2 on h2.slot_id=h1.slot_id
        join queue_entry q1 on h1.queue_id=q1.id join queue_entry q2 on h2.queue_id=q2.id
        join slot s on s.id=h2.slot_id and s.ref=h2.id
        where h1.period_id={p} and h1.state='EXPIRED' and h2.state='HELD' and h2.created>=h1.expires
        and q1.seq<={n} and q2.seq>{n} and q2.seq<={2*n}""")
    assert list(map(int,checks.split()))==[n]*4,checks
    statuses=sql(f"""select o.status,count(*) from outbox o join holds h on o.ref=h.id
        join queue_entry q on q.id=h.queue_id where o.kind='EXPIRE' and h.period_id={p} and q.seq<={n}
        group by o.status""")
    states={status:int(num) for status,num in (s.split() for s in statuses.splitlines())}
    raw=sorted((due,observed[ref][0],observed[ref][1]) for ref,due in deadline.items())
    delays=[at-due for due,at,source in raw]
    assert min(delays)>=0
    if interrupt:
        extra.update(catchUpMs=max(at for _,at,_ in raw)-restart)
    result=dict(label=label,clients=n,peak=max(r[3] for r in rows),holdMs=HOLD,scanMs=INTERVAL,
        durationMs=t1-t0,expiryQueries=scanQueries,selectStatements=count,matched=n,
        cancel=summarize([r[1] for r in rows]),outbox=states,viaScan=sum(1 for _,_,v in raw if v=="scan"),
        observations=raw,**summarize(delays),**extra)
    save(result)
    cleanup(sid)

def main():
    import socket
    assert JAR.exists() and len(PORTS)==2 and all(port>1024 for port in PORTS)
    assert os.getenv("CLINIC_MQ_ENDPOINT","127.0.0.1:8081").startswith("127.0.0.1:")
    assert int(os.environ["CLINIC_REDIS_PORT"])!=6379 and int(os.environ["CLINIC_REDIS_DB"])!=0
    for port in PORTS:
        with socket.socket() as sock:assert sock.connect_ex(("127.0.0.1",port))!=0,"Stop other benchmark JVMs first"
    modes=sys.argv[1:] or ["scan","mq","recovery"]
    setup_users(300)
    for mode in modes:
        assert mode in ("scan","mq","recovery","brokerOnly")
        nodes=Nodes(mode)
        with tempfile.TemporaryDirectory(prefix="clinic-expiry-",ignore_cleanup_errors=True) as folder:
            try:
                nodes.start(folder)
                if mode in ("recovery","brokerOnly"):check_round(nodes,folder,10,1,True)
                else:
                    for i in range(1,4):
                        for n in [10,50,100]:
                            f=DEST/"expiry.jsonl"
                            if f.exists() and any(json.loads(line)["label"]==f"expiry-{n}-{mode}-{i}" for line in f.read_text().splitlines()):continue
                            check_round(nodes,folder,n,i)
            except Exception:
                for path in nodes.logs:print(path.read_text(encoding="utf-8",errors="replace")[-700:])
                raise
            finally:nodes.stop()
if __name__=="__main__":main()

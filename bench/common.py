"""Local, synthetic data only. Commands refuse to target non-loopback hosts."""
import json, os, time, datetime, urllib.request, urllib.error, uuid, concurrent.futures, subprocess
from pathlib import Path

ROOT=Path(__file__).resolve().parent
PORTS=[int(x) for x in os.getenv("CLINIC_PORTS","18089,18090").split(",")]
DBPORT=int(os.getenv("CLINIC_DB_PORT","13316"))
DB=os.getenv("CLINIC_DB","clinicbook")
assert DB in ("clinicbook","clinicbook_bench","clinicbook_cachetest") and DBPORT!=3306, "Run on isolated local database"
def sql(query):
    cmd=["mysql","--no-defaults","--default-character-set=utf8mb4","-h","127.0.0.1","-P",str(DBPORT),"-u",os.getenv("CLINIC_DB_USER","root"),"-N","-B",DB,"-e",query]
    return subprocess.check_output(cmd,encoding="utf-8",env=dict(os.environ,MYSQL_PWD=os.getenv("CLINIC_DB_PASSWORD",""))).strip()
def api(path,data=None,token=None,node=0,allow=(200,)):
    url=f"http://127.0.0.1:{PORTS[node%len(PORTS)]}/api/{path}"
    req=urllib.request.Request(url, None if data is None else json.dumps(data).encode(),headers={"Content-Type":"application/json","Authorization":token or ""})
    try:
        res=urllib.request.urlopen(req,timeout=25)
    except urllib.error.HTTPError as ex:
        res=ex
    body=json.loads(res.read())
    assert res.status in allow,(path,res.status,body)
    return body
def login(n):
    phone=f"188{n:08}"
    code=api("auth/code",dict(phone=phone))["code"]
    return api("auth/login",dict(phone=phone,code=code))["token"]
def ts():
    return int(time.time()*1000)
def publish(capacity=1, periods=1, doctor=1, prime=True):
    admin=login(0)
    dates=sql(f"select day_key from shifts where doctor_id={doctor} and state='PUBLISHED'").splitlines()
    date=datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).date()+datetime.timedelta(days=1)
    while str(date) in dates: date+=datetime.timedelta(days=1)
    stamp=int(datetime.datetime.combine(date,datetime.time(8),tzinfo=datetime.timezone(datetime.timedelta(hours=8))).timestamp()*1000)
    windows=[]
    for i in range(periods):
        start=stamp+i*600000
        windows.append(dict(starts=start,ends=start+600000,opens=ts()-60000,closes=start-60000,cancels=start,capacity=capacity))
    sid=api("admin/shifts",dict(doctorId=doctor,periods=windows),admin)["id"]
    api(f"admin/shifts/{sid}/publish",{},admin)
    if not prime:
        return sid,list(map(int,sql(f"select id from period where shift_id={sid} order by id").splitlines())),str(date)
    items=api(f"schedule?department=1&date={date}")["items"]
    return sid,[x["periodId"] for x in items if x['shiftId']==sid],str(date)
def book(token,patient,period,node=0):
    return api("bookings",dict(patient=patient,period=period,request=uuid.uuid4().hex),token,node)["id"]
def join(token,patient,period):
    return api("waitlist",dict(patient=patient,period=period),token,1)["id"]
def held(patient,p):
    rec=api("records?patient="+str(patient),None,login(patient),1)
    return next((q for q in rec["queues"] if q["period_id"]==p and q["state"]=="HELD"),None)
def summarize(values):
    s=sorted(values)
    import math
    return {k:s[max(0,math.ceil(len(s)*q)-1)] for k,q in [("p50",.5),("p95",.95),("p99",.99),("max",1)]} if s else {}
def setup_users(count):
    rows=",".join(f"({i},'188{i:08}',0)" for i in range(1000,1000+count))
    sql("insert ignore into account(id,phone,admin) values "+rows)
    sql(f"insert ignore into patient(id,label,owner) select id,concat('Test',id),id from account where id between 1000 and {999+count}")
    sql(f"insert ignore into binding(account_id,patient_id) select id,id from patient where id between 1000 and {999+count}")
def cleanup(sid):
    api(f"admin/shifts/{sid}/stop",dict(reason="测试结束"),login(0))

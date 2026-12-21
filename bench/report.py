"""Recompute the published tables from the sanitized JMeter samples. No database needed."""
import csv, gzip, json, math, statistics, sys
from pathlib import Path

ROOT=Path(__file__).resolve().parent
DATA=Path(sys.argv[1]) if len(sys.argv)>1 else ROOT/"results"
def percentiles(values):
    values=sorted(values)
    return {k:values[math.ceil(q*len(values))-1] for k,q in
            [("p50",.5),("p95",.95),("p99",.99),("max",1)]} if values else {}

def read(label):
    with gzip.open(DATA/(label+".csv.gz"),"rt",encoding="utf-8") as f:
        rows=csv.reader(f)
        assert next(rows)==["timeStamp","elapsed","responseCode","allThreads"]
        return [tuple(map(int,x)) for x in rows]

def verify(r):
    label=r["label"]
    rows=read(label)
    n=r["clients"]
    assert max(x[3] for x in rows)==n==r["peak"],label
    if label.startswith("schedule"):
        assert r["total"]==len(rows)
        t=min(x[0] for x in rows)+r["warmup"]*1000
        sample=[x for x in rows if t<=x[0]<t+1000*r["seconds"]]
        assert len(sample)==r["sample"] and all(x[2]==200 for x in sample)
        assert round(len(sample)/r["seconds"],2)==r["rps"]
        values=[x[1] for x in sample]
    elif label.startswith("booking"):
        booked=[x[1] for x in rows if x[2]==200]
        refused=[x[1] for x in rows if x[2]==409]
        assert len(rows)==n and len(booked)==r["booked"]==r["distinctPatients"]==r["distinctSlots"]==10
        assert r["errors"]==r["pending"]==r["openSlots"]==r["availability"]==0
        assert len(refused)==n-10==r["rejected"]
        assert r["success"]==percentiles(booked) and r["refused"]==percentiles(refused)
        duration=max(x[0]+x[1] for x in rows)-min(x[0] for x in rows)
        assert duration==r["durationMs"] and r["bookedPerSecond"]==round(10000/max(1,duration),2)
        values=[x[1] for x in rows]
    else:
        obs=r["observations"]
        assert len(rows)==n==r["matched"]==len(obs) and all(x[2]==200 for x in rows)
        assert r["cancel"]==percentiles(x[1] for x in rows)
        assert sum(v=="scan" for _,_,v in obs)==r["viaScan"]
        assert sum(r["outbox"].values())==n
        values=[at-due for due,at,_ in obs]
        if "restartMs" in r:assert r["catchUpMs"]==max(x[1] for x in obs)-r["restartMs"]
    assert min(values)>=0 and all(r[k]==v for k,v in percentiles(values).items()),label

def median(rows,k):
    return statistics.median(r[k] for r in rows)
def latency(rows,k=None):
    samples=[r[k] for r in rows] if k else rows
    return " / ".join(str(median(samples,p)) for p in ("p50","p95","p99")) if samples[0] else "—"
def change(a,b):
    return f"{(b-a)/a*100:+.1f}%" if a else f"{b-a:+}"
def cells(*v):
    print("| "+" | ".join(map(str,v))+" |")
def heading(*v):
    cells(*v)
    cells(*(["---"]*len(v)))
def pair(name,n,l,r):
    return [[records[f"{name}-{n}-{variant}-{i}"] for i in [1,2,3]] for variant in (l,r)]
def total(r,k):
    return sum(x[k] for x in r)
def both(a,b,k):
    return f"{median(a,k)} → {median(b,k)}"
def diff(a,b,k):
    return change(median(a,k),median(b,k))

def tables():
    levels=[10,50,100]
    print("### 排班查询\n")
    heading("并发","直查 RPS → 缓存 RPS","吞吐变化","直查 P50 / P95 / P99","缓存 P50 / P95 / P99","P95 变化","排班 SELECT 总数（含预热）")
    for n in levels:
        a,b=pair("schedule",n,"db","cache")
        cells(n,both(a,b,"rps"),diff(a,b,"rps"),latency(a),latency(b),diff(a,b,"p95"),
              f'{total(a,"queriesIncludingWarmup"):,} → {total(b,"queriesIncludingWarmup"):,}')
    reads=[r for k,r in records.items() if k.startswith("schedule-")]
    print(f'\n18 组稳态共 {total(reads,"sample"):,} 个请求，错误 {total(reads,"errors")} 个。')
    print("\n### 同时争抢 10 个号\n")
    heading("并发","方案","每轮成功 / 拒绝","成功单/秒","成功 P50 / P95 / P99","拒绝 P50 / P95 / P99","受理 INSERT / 提交行数")
    for n in levels:
        a,b=pair("booking",n,"db","lua")
        for kind,rows in zip(("直连","Lua"),(a,b)):
            cells(n,kind,f'10 / {n-10}',median(rows,"bookedPerSecond"),latency(rows,"success"),latency(rows,"refused"),
                f'{median(rows,"admissionStatements")} / {median(rows,"admissions")}')
    print()
    heading("并发","成功吞吐变化","成功 P95 变化","拒绝 P95 变化","受理 INSERT 变化")
    for n in levels:
        a,b=pair("booking",n,"db","lua")
        def d(k):return diff([r[k] for r in a],[r[k] for r in b],"p95")
        cells(n,diff(a,b,"bookedPerSecond"),d("success"),d("refused") if n>10 else "—",diff(a,b,"admissionStatements"))
    print("\n### 退号与超时递补\n")
    heading("并发","方案","退号 P50 / P95 / P99","递补 P50 / P95 / P99","递补最慢","逾期扫描次数","库内 SELECT","扫描接手 / 总数")
    for n in levels:
        a,b=pair("expiry",n,"scan","mq")
        for kind,rows in zip(("仅扫描","MQ 加扫描"),(a,b)):
            cells(n,kind,latency(rows,"cancel"),latency(rows),max(r["max"] for r in rows),
                median(rows,"expiryQueries"),median(rows,"selectStatements"),f'{total(rows,"viaScan")} / {3*n}')
    print()
    heading("并发","递补 P95 变化","递补 P99 变化","观测窗口内 SELECT 变化")
    for n in levels:
        a,b=pair("expiry",n,"scan","mq")
        cells(n,diff(a,b,"p95"),diff(a,b,"p99"),diff(a,b,"selectStatements"))
    print("\n### 消费中断演练\n")
    heading("重启配置","积压笔数","最后一笔到期至重启","启动进程至全部提交","扫描接手","最慢递补")
    for r in records.values():
        if "restartMs" in r:
            cells("启用扫描" if r["jobsOnRestart"] else "关闭后台任务",r["matched"],r["outagePastLastExpiryMs"],
                  r["catchUpMs"],r["viaScan"],r["max"])
    if (DATA/"edge.jsonl").exists():
        checks=[json.loads(x) for x in (DATA/"edge.jsonl").read_text(encoding="utf-8").splitlines()]
        assert len(checks)==3
        print("\n### 集中失效和单号竞争\n")
        heading("轮次","并发","冷读 P50 / P95 / P99","排班重建次数","抢号全体 P50 / P95 / P99","成功 / 拒绝 / 余号")
        for row in checks:
            i=row["round"]
            for k in ["cold","sole"]:
                samples=read(f"{k}-100-{i}")
                assert len(samples)==max(r[3] for r in samples)==100
                assert percentiles(r[1] for r in samples)==row[k]
                if k=="cold":assert all(r[2]==200 for r in samples)
                else:
                    assert sum(r[2]==200 for r in samples)==row["booked"]==1
                    assert sum(r[2]==409 for r in samples)==row["rejected"]==99
            assert row["rebuilds"]==1 and row["free"]==0
            cells(i,100,latency([row],"cold"),row["rebuilds"],latency([row],"sole"),"1 / 99 / 0")
    if (DATA/"recovery-probes.json").exists():
        for failed in json.loads((DATA/"recovery-probes.json").read_text(encoding="utf-8")):
            rows=read(failed["label"])
            assert len(rows)==failed["publishedExpiryEvents"]==failed["stillHeldAtTimeout"]==10
            assert all(r[2]==200 for r in rows)

if __name__=="__main__":
    if not __debug__:raise RuntimeError("Do not use python -O. Sample verification must remain enabled.")
    records={}
    for file in ["runs.jsonl","expiry.jsonl"]:
        for line in (DATA/file).read_text(encoding="utf-8").splitlines():
            r=json.loads(line)
            assert r["label"] not in records, "duplicate label "+r["label"]
            verify(r)
            records[r["label"]]=r
    assert "expiry-10-recovery-1" in records
    tables()

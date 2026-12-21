# ClinicBook 缓存并发与故障演练

2026 年 12 月 21 日，在同一台开发机对比 `a55b95a` 和 `b8e6f8d`。所有就诊人和排班均为测试数据。业务实现见 [HotData](../src/main/java/com/clinicbook/HotData.java)、[ReadCache](../src/main/java/com/clinicbook/ReadCache.java) 和 [CalendarFallback](../src/main/java/com/clinicbook/CalendarFallback.java)。

## 结果

**双实例同时收到 100 个请求时，100 份有效排班集中失效的静态排班查询从每轮 100 次降到 17 次。** 每轮只重建一次单热点。查询 100 份不同的空排班时，已有科室和出诊日索引可直接判空。如果索引一起失效，三个科室合计查 4 次索引。三轮百人争抢一个号均只有一人成功。

### 排班查询

每个场景做三轮独立采样，每轮 100 个 JMeter 线程同步发起请求，两个应用各收 50 个。下表给出三轮的每轮查询数和耗时分位数的中位数。三轮的应用查询数一致。新版的 3,000 条排班样本全部为 HTTP 200，逐条核对日期、科室、条数、发布状态、余号和降级标志。所有场景均无回源许可超时或意外降级。

| 场景 | 原排班查询 | 新排班查询 | 新索引查询 | 原 P95 毫秒 | 新 P50 毫秒 | 新 P95 毫秒 | 新 P99 毫秒 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100 份有效排班均已缓存 | 0 | 0 | 0 | 73 | 70 | 77 | 79 |
| 击穿，100 人同时查一个过期键 | 1 | 1 | 0 | 183 | 76 | 84 | 84 |
| 雪崩，100 个有效日键同时过期 | 100 | 17 | 0 | 111 | 84 | 90 | 92 |
| 雪崩，5 组七天排班共 35 个日键同时过期 | 35 | 6 | 0 | 162 | 115 | 135 | 137 |
| 同一空日期首次查询 | 1 | 0 | 0 | 191 | 73 | 76 | 77 |
| 同一空日期再次查询 | 0 | 0 | 0 | 73 | 71 | 74 | 76 |
| 穿透，100 份不同空排班 | 100 | 0 | 0 | 91 | 75 | 77 | 77 |
| 同一未知科室首次查询 | 1 | 0 | 0 | 190 | 73 | 77 | 78 |
| 同一未知科室再次查询 | 0 | 0 | 0 | 78 | 76 | 78 | 80 |
| 100 份不同空排班，科室及出诊日索引同时过期 | 未测 | 0 | 4 | 未测 | 86 | 90 | 90 |

- **雪崩**。先预读有效键，再通过 `PEXPIREAT` 设置相同到期时刻，确认全部过期才发请求。动态库存保持就绪。日键仍按科室和日期读取，重建时按科室和周一至周日合并，实际覆盖 17 个和 6 个自然周分组。数量随日期分布变化。两实例的回源峰值各为 6。自然到期另测了 105 个日键，采样时剩余约 239 至 359 秒，库存就绪标记剩余约 538 至 658 秒，余号集合比标记多保留约 10 秒。见 [TTL 毫秒值](../bench/cache-results/ttl.json)。
- **击穿**。首个请求在 Redisson 加锁后复查 Redis。同一进程里的等待者收到完成信号后再读 Redis。三轮单热点分别有 79、81、98 次请求在进程内合并。旧值回填和发布、停诊并发时，Lua 校验版本并拒绝已经失效的回填。库存集合单独丢失时另有 20 并发集成测试，验证仅重建一次并保留预占。
- **穿透**。时段编号 6001 超过测试库当前上限。用不同受理号并发提交同一个不存在时段，每轮 10 次、共 30 次，全部返回 404，未创建预约。旧版查了 30 次时段详情，新版只在第一轮读一次最大编号，三轮详情查询均为零。登录、绑定关系和幂等受理查询仍会执行。范围内删除的时段缓存空值 10 至 20 秒，首次查询仍需回源。见[时段请求记录](../bench/cache-results/missingPeriod.json)。
- **时延波动**。热缓存组 P95 从 73 到 77 毫秒，第一轮周历集中失效的 P95 为 217 毫秒。首次尝试仅使用 Redisson 互斥时，单热点三轮 P95 为 280、181、240 毫秒，因而增加进程内合并。最终三轮为 101、81、84 毫秒。这里的同步突发未测持续吞吐或生产容量。

[旧版逐轮数据](../bench/cache-results/before.csv) · [新版逐轮数据](../bench/cache-results/after.csv) · [双实例计数](../bench/cache-results/checks.jsonl) · [3,000 条逐请求样本](../bench/cache-results/requests.csv.gz)

旧版第二轮的百键过期和百份不同空排班，应用各记录 100 次，MySQL 各记录 99 次，原因未确认。最终构建的 30 组应用计数与 MySQL Performance Schema 对应语句摘要一致。`perNode` 按实例列出排班查询次数，`mysql` 依次列出排班、索引、时段详情的 SQL 增量，均不包括会话、管理查询及其他业务 SQL。分位数取每轮升序第 50、95、99 条。

### 故障期间能做什么

独立 Redis 无持久化。每轮先登录，再停止测试 Redis，依次查询单日和七天排班、尝试挂号和候补，恢复 Redis 后重新查询。每个阶段 10 个并发请求，两实例各 5 个，三轮都不重启应用。

| 观察项 | 三轮结果 |
| --- | --- |
| 断开后的首批单日查询 | 30 次均为 200，耗时 1,012 至 1,042 毫秒。旧版同条件一次试验的 10 次请求均为 503，耗时约 3.35 秒 |
| 紧接着查询七天 | 30 次均为 200，耗时 7 至 28 毫秒，使用冷却期内的只读路径 |
| 断开期间尝试挂号、候补 | 各 30 次均为 503，预约、候补及受理单计数无变化 |
| 恢复后查单日及七天 | 60 次均为 200 且每个出诊时段余号为 3。三轮从 Redis 恢复响应并发出检测信号到两实例都通过检查分别为 1,072、1,309、2,251 毫秒，含每秒轮询间隔 |

两端在只读模式显示出诊安排与余号暂不可查，禁用预约和候补。已停诊、已截止状态照常显示。仅在 Redis 连接失败或超时时降级，主库异常和超出回源上限时返回 503。重连间隔上限为 2 秒，实际恢复还取决于网络、探测及重建。第三轮断开约 40 秒。测试未模拟 Redis 丢失时仍有未决写入的整库灾难恢复，也未验证微信真机或外部服务。见[三轮断连原始记录](../bench/cache-results/outage.json)。

### 挂号正确性

使用新班次和 100 个不同虚构就诊人，先冷读，再同时争抢唯一号源，重复三轮。每轮静态排班只重建 1 次，恰好 1 人预约成功、99 人收到 HTTP 409，主库仅 1 条有效预约，接口余号为 0。每轮结束后执行停诊清理。[逐轮结果](../bench/cache-results/edge.jsonl) · [600 条冷读及抢号样本](../bench/cache-results/race.csv.gz)

## 如何复跑

本机使用 JDK 17、MySQL 8、Redis 6.2.6、Apache JMeter 5.6.3 和 Python 3。两个进程各使用 4 个处理器、300 MiB 最大堆、24 个数据库连接。关闭后台任务和 RocketMQ 以分离预热和消息影响。原有消息链路实测另见[历史报告](performance.md)。

只在隔离开发机上启动两个本地应用。事先在本机 13316 的独立 MySQL 建立空库 `clinicbook_cachetest`，开启 Performance Schema 并允许读取语句摘要。使用单独的空 Redis 进程，绑定 127.0.0.1 的 16481 端口，关闭持久化。不要复用演示或业务实例。将 `mysql`、`redis-cli`、`java`、`python` 放入 PATH，配置 `JMETER_HOME` 指向安装目录。先执行 `mvn -B -ntp package`。

以下环境变量在三个 PowerShell 终端分别设置。MySQL 账号和口令可通过 `CLINIC_DB_USER`、`CLINIC_DB_PASSWORD` 提供。

```powershell
$env:CLINIC_DB='clinicbook_cachetest'
$env:CLINIC_DB_PORT='13316'
$env:CLINIC_REDIS_PORT='16481'
$env:CLINIC_REDIS_DB='0'
$env:CLINIC_PORTS='18141,18142'
$env:CLINIC_BIND='127.0.0.1'
$env:CLINIC_DEMO='true'
$env:CLINIC_JOBS='false'
$env:CLINIC_MQ='false'
$env:CLINIC_BENCH='false'
$env:SPRING_SQL_INIT_DATA_LOCATIONS='classpath:demo.sql'
```

第一个终端设置 `$env:CLINIC_PORT='18141'`，第二个设置 `$env:CLINIC_PORT='18142'`，分别启动同一构建包。

```powershell
java -XX:ActiveProcessorCount=4 -Xms64m -Xmx300m -jar target/clinicbook-0.1.0.jar
```

在第三个终端运行[缓存专项脚本](../bench/cache_check.py)。首次执行 `seed` 用管理接口创建 3 个科室各 35 天的出诊安排，每个班次只设一个容量为 3 的时段。若当日已生成这 105 个班次且尚未做抢号测试，可在测试 Redis 重启后用 `warm` 重新预读。每次重新采样设置新的 `CLINIC_CACHE_RESULTS` 目录，默认输出到 `bench/local-results/cache`。

```powershell
python bench/cache_check.py seed
python bench/cache_check.py run
python bench/cache_check.py cold
python bench/cache_check.py missing
```

故障演练脚本会等待操作者按提示停止并重启**专用的 16481 进程**。三轮分别保留数据。最后执行[单号争抢脚本](../bench/edge.py)，该脚本会写入虚构账号、预约和停诊记录，输出到 `bench/local-results`。

```powershell
1..3 | ForEach-Object {
    $env:CLINIC_CACHE_RESULTS="bench/local-results/cache/outage$_"
    python bench/cache_check.py outage
    if ($LASTEXITCODE) { throw '故障验证未通过' }
}
python bench/edge.py
```

常规回归命令与专用测试库要求见[运行说明](../README.md#回归测试)。[缓存设计及边界](architecture.md#缓存和故障处理)说明失效失败、过载与未决预占的处理。

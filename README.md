# ClinicBook 门诊预约与候补

患者可以在电脑端网上预约平台或微信小程序挂号。网页版支持按科室和医生搜索、查看七天排班、翻周查号。满号时按时段登记候补，退号优先留给队首。每轮默认留号 1 小时，最晚到挂号截止。同一就诊人同一班次最多有一份有效预约、候补或留号。管理员可发布多时段排班，也能预览停诊影响并逐人通知。

[需求规格与验收用例](docs/ClinicBook-需求规格说明书.md) · [架构与事务设计](docs/architecture.md) · [开发路线及验收记录](docs/roadmap.md) · [实测数据](docs/performance.md) · [小程序配置](miniprogram/README.md)

![电脑端网上预约平台的出诊周历、医生时段和候补入口](docs/images/kiosk.png)

[查看窄屏效果](docs/images/kiosk-narrow.png)。[查看按医生查询和挂退号时间](docs/images/doctor.png)。小程序源码在 [miniprogram/src](miniprogram/src)。

## 本地运行

使用 JDK 17、Maven 3.9、MySQL 8.0、Redis 6.2 和 RocketMQ 5.x。后端为 Spring Boot 2.7、MyBatis-Plus、Spring Data Redis、Lua 和 Redisson。网页的 Vue 2、Axios 和 Element UI 通过 Maven WebJars 随应用打包，无需另起前端服务。

1. 准备独立的 MySQL 库及 Redis 逻辑库。可用 `CREATE DATABASE clinicbook CHARACTER SET utf8mb4;` 建库。使用有建表权限的本地开发账号，应用启动时运行 [schema.sql](src/main/resources/schema.sql)。口令通过当前进程环境提供。
2. 本地完整模式先启动 RocketMQ 的 NameServer、Broker 和 gRPC Proxy。启用定时消息，创建专用 DELAY 主题和消费组，命令见下一节。
3. 在项目根目录执行以下 PowerShell 命令。示例显式开启模拟验证码，加载虚构档案和科室，不接入真实患者数据。

```powershell
$env:CLINIC_DB='clinicbook'
$env:CLINIC_DB_USER='root'
$env:CLINIC_REDIS_DB='1'
$env:CLINIC_DEMO='true'
$env:SPRING_SQL_INIT_DATA_LOCATIONS='classpath:demo.sql'
$env:CLINIC_MQ_ENDPOINT='127.0.0.1:8081'
mvn -B -ntp package
java -jar target/clinicbook-0.1.0.jar
```

访问[网上预约平台](http://127.0.0.1:8089/)。默认仅加载演示账号及基础目录，可以由管理员创建排班，或按下方说明生成演示周历。只想验证基础流程时可在启动前设置 `$env:CLINIC_MQ='false'`，应用将使用逾期扫描。完整模式恢复为 `true`。默认只监听本机，演示和压测开关均默认关闭，请勿将已打开演示登录的服务暴露到公网。

### 体验网上预约

在开启演示登录的本机服务上运行 `node demo/portal.cjs`（Node.js 22 以上）。[脚本](demo/portal.cjs)通过管理接口补充虚构科室、医生以及接下来六天内的示例班次，默认访问本机 8089 端口。遇到已有的同一医生、日期和半天会跳过。脚本不替患者挂号，空库中满号状态需要通过实际预约产生。若准备按下文练习单号候补，请使用独立的空演示库或另选空闲班次。

1. 在搜索框输入「林医生」，查看这位医生一周的出诊日。点击医生筛选项旁的关闭按钮，回到心血管内科全部排班。
2. 点击日期选择时段，展开「挂退号时间」查看放号、挂号和退号截止。访客选定时段后，使用演示手机号获取验证码并登录。
3. 核对就诊人、医生和时间后提交。余号在登录期间发生变化时，按页面提示重新选时段。收到留号提醒后到「候补记录」确认。

网页版沿用公共设备空闲两分钟退出机制。界面依据见[产品场景](PRODUCT.md)和[设计说明](DESIGN.md)。

### RocketMQ

本次联测使用 5.3.3 本地 Proxy 模式。配置 Broker 的 `timerWheelEnable=true`，使 Proxy 地址与 `CLINIC_MQ_ENDPOINT` 一致。从 RocketMQ 根目录执行以下命令。示例使用默认 NameServer 端口，按本地集群名替换 `DefaultCluster`。

```sh
# 在两个终端中分别启动
sh bin/mqnamesrv
sh bin/mqbroker -n 127.0.0.1:9876 --enable-proxy

# 服务就绪后执行一次
sh bin/mqadmin updateTopic -n 127.0.0.1:9876 -c DefaultCluster -t clinic-hold-expire -a +message.type=DELAY
sh bin/mqadmin updateSubGroup -n 127.0.0.1:9876 -c DefaultCluster -g clinicbook-expiry
```

Windows 可用发行包对应的启动脚本或 Java 入口。应用连接 Proxy 的 gRPC 端口，与 `mqadmin` 所用的 NameServer 端口不同。同一集群中共享消费组的实例必须指向同一业务库。测试环境和部署环境应隔离。

## 跑通第一次候补

| 演示手机号 | 角色 | 操作 |
| --- | --- | --- |
| `18800000000` | 管理员 | 登录 → 排班管理。明天上午给林医生设 1 个号，保存草稿并发布 |
| `18800000001` | 示例甲 | 选择心血管内科和明天，预约该时段 |
| `18800000002` | 示例乙 | 在另一会话中候补，检查等待人数 |
| `18800000003` | 示例丙 | 排在乙之后。甲退号，乙放弃或到期，丙在候补记录中确认，查看预约号 |
| `18800000004` | 示例丁 | 初次演示时可以代甲办理。甲可在就诊人管理撤销授权 |

模拟验证码会自动填入，重复操作可使用独立浏览器会话。确认成功后管理员可预览停诊，填写原因并确认。预约、候补和站内通知都可查看结果。为方便短演示可将 `CLINIC_HOLD_MS` 设为 `15000`，所有实例应一致。

## 配置

| 环境变量 | 默认值或用途 |
| --- | --- |
| `CLINIC_BIND`、`CLINIC_PORT` | `127.0.0.1`、`8089` |
| `CLINIC_DB_HOST`、`CLINIC_DB_PORT`、`CLINIC_DB` | `127.0.0.1`、`3306`、`clinicbook` |
| `CLINIC_DB_USER`、`CLINIC_DB_PASSWORD` | 业务库账号与口令 |
| `CLINIC_REDIS_HOST`、`CLINIC_REDIS_PORT`、`CLINIC_REDIS_DB`、`CLINIC_REDIS_PASSWORD` | 默认本机 6379、库 0 |
| `CLINIC_MQ`、`CLINIC_MQ_ENDPOINT` | 默认启用，本机 Proxy 8081 |
| `CLINIC_HOLD_MS`、`CLINIC_SCAN_MS` | 留号 3600000 毫秒（1 小时），扫描间隔 30000 毫秒 |
| `CLINIC_JOBS` | 默认启用发件、预热、补偿和扫描任务 |
| `CLINIC_DEMO`、`CLINIC_BENCH` | 分别开启模拟身份和对照测试路径，两者默认关闭 |
| `WX_APPID`、`WX_SECRET`、`WX_HOLD_TEMPLATE`、`WX_TEMPLATE_FIELDS` | 后端微信配置，详见[小程序说明](miniprogram/README.md) |

## 排班缓存与故障演练

缓存命中时只刷新动态余号。集中失效时按科室合并同周查询，未知科室和空日期由索引过滤。Redis 暂不可用时，网页和微信小程序可继续查看出诊时间，余号显示暂时无法查询，暂停预约和候补。恢复后刷新页面，若会话丢失需重新登录。

[查看缓存专项压测、故障演练及复跑步骤](docs/cache.md) · [查看缓存键及管理指标](docs/architecture.md#缓存和故障处理)

## 回归测试

普通 `mvn test` 运行不依赖外部服务的测试。HTTP 集成测试须先创建空的 `clinicbook_test` 库，启动**专用本机** MySQL 和 Redis。测试会清空该库的挂号相关表及 Redis 逻辑库 13 中的 `cb:*` 测试键。故障注入需要测试库的建删触发器权限。测试不需要 RocketMQ，真实双实例联测和 JMeter 命令见[压测说明](docs/performance.md)。

```powershell
$env:CLINIC_DB_PORT='13316'
$env:CLINIC_REDIS_PORT='16379'
$env:CLINIC_IT='true'
mvn -B -ntp test
node --test tests/*.test.cjs
```

浏览器和小程序页面联测使用另一个空演示库和独立 Redis 逻辑库。打开演示登录，配置 `demo.sql` 并在本机 18091 启动应用。脚本会发布、预约和停诊测试班次。使用 Node.js 22 以上、Chrome 和可由 Node 解析的 Playwright。小程序脚本通过本地接口桥接模拟微信运行环境。

```powershell
$env:KIOSK_URL='http://127.0.0.1:18091/'
npm install --no-save --package-lock=false playwright
node tests/kiosk.cjs
node tests/mini-flow.cjs
```

## 适用范围

此版本用于虚构档案的开发演示和并发验证。真实医院身份核验、读卡、短信、支付与医保均在当前范围外。微信接口已实现，外部凭据、已获批模板、HTTPS 域名和真机联调需由实际部署提供。仓库不包含个人简历、学习资料、真实 AppID、私钥或口令。

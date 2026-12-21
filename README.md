# ClinicBook

ClinicBook 是一个面向单院场景的门诊预约与候补系统，提供电脑端网上预约平台、微信小程序和门诊管理功能。患者可以查询科室、医生和出诊时段，办理预约、退号和候补；管理员可以维护排班、发布停诊并查看处理结果。

> 当前版本用于开发演示和并发验证，系统中的患者、医生、排班和手机号均为虚构数据。请勿将演示配置直接用于生产环境。

![ClinicBook 电脑端预约平台](docs/images/kiosk.png)

## 功能概览

- **排班查询**：按科室、医生和日期查询最多七天的出诊安排及挂号窗口。
- **预约与退号**：通过网页或微信小程序共用号源，提交结果以服务端事务为准。
- **候补管理**：满号后按时段登记候补。退号后系统按队列分配留号，患者在截止时间前确认即可完成预约。
- **就诊人授权**：支持本人及已授权家属办理业务，授权可随时撤销。
- **管理端**：维护科室、医生和排班，发布班次，预览停诊影响并发送站内通知。
- **可靠性设计**：使用 Redis 处理排班缓存和入口预占，使用 MySQL 保存最终业务状态，使用 RocketMQ 处理候补留号到期消息。

## 系统组成

| 模块 | 说明 |
| --- | --- |
| Spring Boot 服务 | 提供网页、微信小程序和管理端共用的 HTTP API |
| 电脑端预约平台 | 随后端一起打包，无需单独启动前端开发服务 |
| 微信小程序 | 源码位于 [`miniprogram/src`](miniprogram/src) |
| 演示数据脚本 | [`demo/portal.cjs`](demo/portal.cjs) 创建虚构科室、医生和排班 |

## 技术栈

- Java 17、Spring Boot 2.7、MyBatis-Plus
- MySQL 8.0、Redis 6.2、RocketMQ 5.x
- Vue 2、Axios、Element UI（通过 WebJars 随后端打包）
- 原生微信小程序

## 项目结构

```text
src/main/java/             服务端业务代码
src/main/resources/        配置、数据库脚本和网页静态资源
miniprogram/src/           微信小程序源码
demo/portal.cjs            本地演示排班脚本
tests/                     Node.js 页面和接口测试
docs/                      需求、架构、缓存和压测文档
```

## 本地运行

### 环境要求

- JDK 17 或更高版本
- Maven 3.9 或更高版本
- MySQL 8.0
- Redis 6.2 或更高版本
- Node.js 22 或更高版本（仅演示脚本和 Node.js 测试需要）

### 1. 准备数据库和 Redis

创建一个空的业务库。应用首次启动时会自动执行 [`schema.sql`](src/main/resources/schema.sql)。下面示例使用本机 MySQL 和 Redis，数据库密码通过环境变量传入。

```sql
CREATE DATABASE clinicbook CHARACTER SET utf8mb4;
```

### 2. 启动演示服务

下面的配置启用虚构账号和演示数据，并关闭 RocketMQ，候补到期由定时扫描处理，适合快速验证基础流程。

```powershell
$env:CLINIC_DB='clinicbook'
$env:CLINIC_DB_USER='root'
$env:CLINIC_DB_PASSWORD='your-password'
$env:CLINIC_REDIS_DB='1'
$env:CLINIC_DEMO='true'
$env:CLINIC_MQ='false'
$env:SPRING_SQL_INIT_DATA_LOCATIONS='classpath:demo.sql'

mvn -B -ntp package
java -jar target/clinicbook-0.1.0.jar
```

服务默认监听 `http://127.0.0.1:8089/`。

### 3. 创建演示排班

保持服务运行，在另一个终端执行：

```powershell
node demo/portal.cjs
```

演示账号如下。启用 `CLINIC_DEMO=true` 后，验证码会自动填入。

| 手机号 | 角色 |
| --- | --- |
| `18800000000` | 管理员 |
| `18800000001` 至 `18800000004` | 演示患者 |

## RocketMQ 模式

生产式候补到期处理需要 RocketMQ 5.x 的 NameServer、Broker 和 Proxy。启动后设置：

```powershell
$env:CLINIC_MQ='true'
$env:CLINIC_MQ_ENDPOINT='127.0.0.1:8081'
```

应用使用主题 `clinic-hold-expire` 和消费组 `clinicbook-expiry`。RocketMQ 的本地启动、主题创建和双实例联测步骤见 [`docs/performance.md`](docs/performance.md)。

## 主要配置

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `CLINIC_BIND` / `CLINIC_PORT` | `127.0.0.1` / `8089` | 服务监听地址和端口 |
| `CLINIC_DB_HOST` / `CLINIC_DB_PORT` / `CLINIC_DB` | `127.0.0.1` / `3306` / `clinicbook` | MySQL 连接信息 |
| `CLINIC_DB_USER` / `CLINIC_DB_PASSWORD` | `root` / 空 | MySQL 账号和密码 |
| `CLINIC_REDIS_HOST` / `CLINIC_REDIS_PORT` / `CLINIC_REDIS_DB` | `127.0.0.1` / `6379` / `0` | Redis 连接信息 |
| `CLINIC_MQ` / `CLINIC_MQ_ENDPOINT` | `true` / `127.0.0.1:8081` | 是否启用 RocketMQ 及其 Proxy 地址 |
| `CLINIC_HOLD_MS` | `3600000` | 候补留号时长，单位为毫秒 |
| `CLINIC_SCAN_MS` | `30000` | 到期扫描间隔，单位为毫秒 |
| `CLINIC_JOBS` | `true` | 是否启用后台扫描、补偿和缓存预热任务 |
| `CLINIC_DEMO` | `false` | 是否启用模拟登录和演示身份 |
| `WX_APPID` / `WX_SECRET` | 空 | 微信登录凭据，仅由服务端读取 |
| `WX_HOLD_TEMPLATE` / `WX_TEMPLATE_FIELDS` | 空 / `thing1,time2` | 微信候补订阅消息配置 |

## 测试

运行不依赖外部业务服务的测试：

```powershell
mvn -B -ntp test
node --test tests/*.test.cjs
```

运行 MySQL 和 Redis 集成测试前，请准备独立的 `clinicbook_test` 数据库以及专用实例或端口。测试会清理业务表和 Redis 测试键，不要连接生产或日常开发环境。

```powershell
$env:CLINIC_DB_PORT='13316'
$env:CLINIC_REDIS_PORT='16379'
$env:CLINIC_IT='true'
mvn -B -ntp test
```

网页和小程序流程测试需要先启动一个隔离的演示服务，再执行：

```powershell
$env:KIOSK_URL='http://127.0.0.1:18091/'
npm install --no-save --package-lock=false playwright
node tests/kiosk.cjs
node tests/mini-flow.cjs
```

## 微信小程序

微信开发者工具导入 [`miniprogram`](miniprogram) 目录，源码根目录选择 `src/`。首次使用时复制 `project.config.example.json` 为 `project.config.json`，再填写本地 AppID。完整的本地导入、域名配置和微信服务端接入说明见 [`miniprogram/README.md`](miniprogram/README.md)。

## 相关文档

- [需求规格说明书](docs/ClinicBook-需求规格说明书.md)
- [架构与事务设计](docs/architecture.md)
- [缓存并发与故障演练](docs/cache.md)
- [并发实测与复跑步骤](docs/performance.md)
- [产品场景说明](PRODUCT.md)
- [界面设计说明](DESIGN.md)

## 适用范围

此版本面向开发演示、功能验收和并发验证。当前不包含真实医院身份核验、读卡、短信、支付、医保或医院信息系统对接。启用模拟登录后请仅绑定本机或隔离网络，禁止将服务暴露到公网。

## 许可证

[MIT License](LICENSE)

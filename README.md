<h1 align="center">潮汐剧场 · 线上抢票平台</h1>
<p align="center">校园与小型演出的排期、限量抢票和预约接待</p>
<p align="center"><a href="#快速开始">快速开始</a> · <a href="#页面预览">页面预览</a> · <a href="#并发验证与测试">实测结果</a> · <a href="#api">API</a></p>

![潮汐剧场演出排期，包含演出季主视觉、类型筛选和三张节目票卡](docs/assets/home-desktop.png)

## 项目简介

观众可以搜索演出或场地、按类型筛选、在开售后选票档抢票，然后查看预约凭证。主办方可查看各场次的余票、已确认订单和待投递数。项目预置四类演出和五个票档，包含可售和即将开售场次。

> 演示用昵称可以直接登录，预约无支付环节。主办方需要单独的口令。

## 核心功能

| 场景 | 实现 |
| --- | --- |
| 防超卖与一人一单 | Redis Lua 一次检查开售窗口、场次购买记录和票档余票，并原子写入预扣与待投递记录。MySQL 使用条件扣减和成功订单唯一键保护库存与购买资格。 |
| 异步下单削峰 | HTTP 返回 `202 Accepted`，后台批量转发 Redis 待投递记录到 Kafka。消费端在事务内扣数据库库存并写订单，用户可按订单号轮询最终状态。 |
| 数据与缓存最终一致 | MySQL 在落单事务中写缓存 Outbox。提交后删除 Redis 和本地缓存；删除失败时转 Kafka 重试。物理 TTL 覆盖长期积压期间的残留缓存。 |
| 多级缓存 | Caffeine L1 和 Redis L2 缓存场次与票档元数据。逻辑过期后先返回旧快照，由持有互斥锁的线程异步重建；空值缓存拦截重复缺失查询。 |
| 多维滑动窗口限流 | `@RateLimit` + Spring AOP + Redis 有序集合。全局、客户端 IP 和登录昵称可同时限流，拒绝时返回 HTTP 429 与 `Retry-After`。 |

## 技术栈

Java 21 · Spring Boot 3.5 · MyBatis-Plus · MySQL 8 · Redis 7 / Lua · Apache Kafka 3.9（KRaft）· Caffeine · Actuator / Micrometer / Prometheus · 原生 HTML、CSS、JavaScript

## 架构与数据模型

![浏览器、Spring Boot、两级缓存、Kafka 及 MySQL 的连接关系](docs/assets/architecture.svg)

![浏览器提交预约直至查询结果的时序图](docs/assets/reservation-flow.svg)

![场次、票档、订单、缓存 Outbox 的关系图](docs/assets/schema.svg)

| 表 | 职责 |
| --- | --- |
| `show_session` | 演出名称、类型、场地、开始时间、开票区间与封面 |
| `ticket_tier` | 场次内票档、价格、初始配额与 MySQL 剩余库存 |
| `ticket_order` | 订单状态与归属。生成列 `successful_buyer` 仅为已确认订单生成买家值，和场次 ID 构成唯一键 |
| `cache_outbox` | 在库存事务中记录待删除的场次缓存，含重试时间 |

## 快速开始

需要 Docker Compose v2 和 JDK 21 或以上。Maven Wrapper 固定 Maven 3.9.11。

```bash
git clone https://github.com/ghost200156/tide-theater-ticketing.git
cd tide-theater-ticketing
docker compose up -d --wait
./mvnw spring-boot:run
```

PowerShell 使用 `.\mvnw.cmd spring-boot:run`。打开 [http://localhost:8080](http://localhost:8080)；主办方在登录弹窗填写 `tide-host`（可用环境变量替换）。数据库表和四个演出场次会在首次启动时自动写入，已有库存和订单会保留。种子日期以首次写入时间为基准，页面按北京时间显示。

```bash
./mvnw verify
java -jar target/tide-theater-1.0.0.jar
docker compose ps
```

停止依赖可运行 `docker compose stop`。

### 应用配置

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `PORT` | `8080` | HTTP 端口 |
| `MYSQL_URL` | `jdbc:mysql://127.0.0.1:3307/tide?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` | MySQL JDBC 连接 |
| `MYSQL_USER` / `MYSQL_PASSWORD` | `tide` / `tide_local` | 本地数据库凭据 |
| `REDIS_HOST` / `REDIS_PORT` | `127.0.0.1` / `6380` | Redis 地址 |
| `KAFKA_SERVERS` | `localhost:9092` | Kafka 外部监听地址 |
| `ORGANIZER_CODE` | `tide-host` | 本地演示主办方口令 |

## API

| 方法与路径 | 行为 |
| --- | --- |
| `POST /api/auth/login` | 接收 `username` 和可选 `organizerCode`，返回 12 小时演示令牌 |
| `GET /api/shows?q=…&category=…` | 排期、筛选或关键词搜索，返回各场的票档与余票 |
| `GET /api/shows/{id}` | 演出时间、场地、票档、开售时间、实时余票与服务器时间 |
| `POST /api/shows/{id}/grab` | 传 `{"tierId":11}`。受理为 `202 ACCEPTED`，重复为 `200 EXISTING`，售罄或非售票期为 `409` |
| `GET /api/orders` | 当前登录昵称的预约记录 |
| `GET /api/orders/{id}` | `PENDING`、`CONFIRMED` 或 `FAILED` |
| `GET /api/organizer/stats` | 主办方查看数据库库存、Redis 可售余票、已确认数和待投递积压 |
| `GET /actuator/health` · `GET /actuator/prometheus` | 依赖健康状态与运行指标 |

以下示例使用 Bash 和 `jq`。用首次受理或重复请求返回的 ID 查询结果。

```bash
BASE=http://localhost:8080
curl -fsS "$BASE/api/shows"
curl -fsS "$BASE/api/shows/1"
TOKEN=$(curl -fsS "$BASE/api/auth/login" \
  -H 'Content-Type: application/json' \
  -d '{"username":"tide_guest"}' | jq -r .token)
ORDER=$(curl -fsS "$BASE/api/shows/1/grab" \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"tierId":11}' | jq -r .orderId)
curl -fsS "$BASE/api/orders/$ORDER" -H "Authorization: Bearer $TOKEN"
curl -fsS "$BASE/api/orders" -H "Authorization: Bearer $TOKEN"
```

## 实现细节

### Redis 原子预扣与重放

`reserve.lua` 以 Redis 服务器时间判定开售。每场维护 `buyer → orderId`，一位买家可以改选票档后再次提交，但会得到同一订单号。首次受理时，同一个 Lua 调用扣 Redis 余票、记录买家与订单，并写入 Kafka 待投递 Hash；预扣与待投递记录一起持久化。失败补偿脚本只有在买家仍绑定该笔订单时才回补库存并清理购买资格。

### Kafka 异步订单

`Messaging` 在 Kafka 确认投递后清理 Redis 待投递项。应用如果在 ACK 后、清理前退出，重启可能重复发送。订单事务通过订单主键、行锁和已确认买家唯一键处理重放；条件更新 `WHERE stock > 0` 守住最终库存下限。主消费者失败后最多重试三次，再进入 `tide.orders.v1.DLT`。死信消费者持久化失败状态并用 Lua 释放预扣；已确认订单收到重放时保留原订单。

### 缓存旁路与删除补偿

落单、数据库扣减和 Outbox 记录在同一事务提交。定时任务读取已提交记录并删除缓存，随后清掉 Outbox。删除异常时发送 `tide.catalog.invalidate.v1`；补偿消费者重复执行删除，直到成功。Kafka 投递异常时 Outbox 保留，定时任务会重新尝试。

L1 缓存最多保留 3 秒。普通 L2 快照 30 秒逻辑过期、90–110 秒物理过期；空值快照 12 秒逻辑过期、15 秒物理过期。Caffeine 合并单实例同一场次的冷读，Redis 互斥锁协调跨实例回源。逻辑过期时先返回旧快照，再异步刷新。持有有效锁令牌才能写 L2，删除缓存时清除锁以阻止失效的重建写回，Redis Pub/Sub 通知各实例清理 L1。余票单独从 Redis 预扣键读出。

### AOP 滑动窗口

每个维度维护独立的 Redis ZSET，同一 Lua 先移除窗口外记录并检查所有维度，全部通过后才写入本次请求。每次用独立成员避免同毫秒事件相互覆盖。抢票默认每 10 秒全局 1500 次、单 IP 350 次、单账号 5 次；HTTP 客户端地址来自直接连接，部署到反向代理后需配置可信代理地址提取策略。

### 简历可写的额外亮点

- **可恢复的异步投递与幂等落单**。预扣请求随 Redis AOF 持久化、Kafka 批量转发以 ACK 为界，MySQL 事务和两层唯一约束处理重复消费，死信可释放失败预扣。
- **可观测的业务链路**。API 返回 `X-Trace-Id` 并将该标识传到 Kafka 下单事件，MDC 将其写入消费者日志。用 Prometheus 追踪抢票分类结果、限流拒绝、缓存命中和删除补偿；主办方可直接查看库存和积压。
- **可复跑的验证**。JUnit 集成测试在真实容器依赖上执行，注入一次缓存删除失败与订单写入失败，验证补偿和死信流程。GitHub Actions 随提交执行真实依赖测试；Node 脚本单独报告请求吞吐和 P99。

## 并发验证与测试

本地验证环境为 Windows 11、Docker Desktop、MySQL 8.4.13、Redis 7.4.12、Kafka 3.9.1 和 JDK 25（编译目标 Java 21）。Maven 共运行 7 项测试，全部通过。

| 实测场景 | 结果 |
| --- | --- |
| 并发抢票脚本 | 场次 4 票档 41 有 12 张余票，40 个并发请求得到 12 个受理、28 个售罄。MySQL 新增 12 张已确认订单，MySQL 与 Redis 余票均为 0。 |
| 请求与确认延迟 | 40 个 HTTP 请求用时 246.75 ms，162.11 请求/秒，HTTP P99 为 244.23 ms。应用轮询观测到的确认 P99 为 14.65 秒。 |
| 防重复与限流 | 同一买家重放 4 次均返回原订单号，第 6 次提交返回 HTTP 429 和 `Retry-After: 10`。集成测试还验证了同一买家跨票档并发时只受理一次。 |
| 缓存与异常恢复 | 验证 Caffeine、Redis、DB 回源、逻辑过期刷新、空值命中。故障注入覆盖 Kafka 缓存补偿、订单重试及 DLT 库存回补。浏览器在 Kafka 暂停期间读到排队状态，恢复 Kafka 后同一订单进入成功状态。 |

原始 [并发脚本结果](docs/verification/burst.json) 来自一次本地测试，确认延迟包含应用的异步处理与轮询。

```bash
./mvnw test                         # 订单事务单元测试
TIDE_INTEGRATION=true ./mvnw verify # 真实 Redis、Kafka、MySQL 集成测试
node scripts/burst.mjs              # 在运行中的演示服务上做并发验证
```

PowerShell 先设置 `$env:TIDE_INTEGRATION='true'` 再执行 `.\mvnw.cmd verify`。集成测试向连接的数据库写独立的测试场次，适合使用专用本地栈或 CI。并发脚本消耗目标票档的实际余票，默认使用场次 4、票档 41；可以用 `TIDE_SESSION`、`TIDE_TIER` 和 `TIDE_BASE_URL` 指定自己的测试实例。P99 采用最近秩法；确认 P99 从首批提交开始，包含轮询间隔。

## 页面预览

| 场次详情与票档 | 排队反馈 | 预约凭证 |
| --- | --- | --- |
| ![场次详情及可选票档](docs/assets/show-detail.png) | ![Kafka 暂停时的真实排队反馈](docs/assets/order-pending.png) | ![确认结果与订单凭证](docs/assets/order-confirmed.png) |

| 我的订单 | 主办方工作台 | 手机端 |
| --- | --- | --- |
| ![我的订单](docs/assets/orders.png) | ![主办方实时库存与订单](docs/assets/organizer.png) | ![390 像素宽的手机排期页](docs/assets/home-mobile.png) |

截图来自本地启动的应用。复现需要 Node.js 和 Edge，或通过 `TIDE_BROWSER` 指向 Chromium 可执行文件。浏览器脚本会预约一张种子场次学生票。

```bash
npm install --prefix .local playwright-core
node scripts/capture.mjs
```

## 项目结构

```text
.github/workflows/             GitHub Actions 真实栈验证
docs/assets/                   架构图、时序图、ER 图与浏览器截图
scripts/                       并发验证与浏览器截图
src/main/java/theater/tide/    API、限流、缓存、异步落单及数据访问
src/main/resources/lua/       Redis 预扣、回补、限流和缓存锁脚本
src/main/resources/static/    同源前端与本地 SVG 插图
src/main/resources/*.sql      MySQL 表与种子数据
src/test/                     单元测试、并发及补偿集成测试
```

## 部署边界

Compose 使用单节点 Redis、Kafka 和 MySQL。预扣状态依赖 Redis 数据卷与 AOF，清空 Redis 或单独恢复 MySQL 前需暂停抢票并核对未完成订单。公开部署时应接入可信身份认证和 HTTPS，替换演示口令，限制 Actuator 访问，并为依赖配置持久化、备份和告警。

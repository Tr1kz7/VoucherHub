# VoucherHub · 券券通

券券通是一个本地生活优惠券平台。用户可以浏览商铺、领取普通券、参与限时秒杀，在券包里查看或退回未使用的券，也可以关注商铺，订阅秒杀券上新邮件。

项目基于黑马点评扩展，采用 **Spring Boot + React** 前后端分离架构。普通券在请求内完成领取，秒杀券通过 Redis 预扣库存、RocketMQ 异步下单，前端按订单号查询最终结果。

[本地启动](#本地启动) · [体验领券](#体验领券) · [秒杀流程](#秒杀流程) · [核心设计与源码](#核心设计与源码) · [测试与排查](#测试与排查)

## 技术栈

| 模块 | 技术与职责 |
| --- | --- |
| Web 前端 | React 19、TypeScript、Vite，提供商铺、券包、站内信和个人中心页面 |
| 后端服务 | Java 8、Spring Boot 2.3、MyBatis-Plus，处理登录、商铺查询、领券及退券 |
| 数据存储 | MySQL 8 保存订单、库存和通知任务，Redis 保存登录态、商铺缓存、预扣凭证及排队请求 |
| 并发与消息 | Lua 原子预扣，Redisson 协调订单处理，RocketMQ 承载事务消息和站内信投递 |
| 本地环境 | Docker Compose 启动中间件和 Nginx，Node.js 提供模拟短信收件箱 |

## 本地启动

以下命令在 **Windows PowerShell** 中从仓库根目录执行。准备好 JDK 8、Maven 3.9、Node.js 22.12+（含 npm）以及带 Compose 的 Docker Desktop。确认 Docker Desktop 已启动，终端能执行 `docker compose version`。

### 1. 配置本地环境

```powershell
if (-not (Test-Path .\deploy\.env)) {
    Copy-Item .\deploy\.env.example .\deploy\.env
}
New-Item -ItemType Directory -Force .\deploy\data\images | Out-Null
```

编辑 `deploy/.env`，将 `MYSQL_ROOT_PASSWORD`、`MYSQL_PASSWORD` 和 `REDIS_PASSWORD` 替换为本地密码。保持 `KEY=value` 格式，不加引号。首次体验保留 `SMTP_ENABLED=false`，邮件只写入本地日志。请勿提交 `.env`。

### 2. 构建前端并启动依赖

```powershell
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend run build
```

首次创建 RocketMQ 数据卷时，先把存储目录交给容器内的 `rocketmq` 用户。新卷的目录可能归 `root` 所有，导致 Broker 无法创建 `store/config`，启动后立即退出。已有可正常使用的卷可跳过这一步。

```powershell
docker compose -f deploy/compose.yaml run --rm --no-deps --user root --entrypoint sh broker -c 'chown rocketmq /home/rocketmq/store'
```

启动五个容器并检查运行状态。

```powershell
docker compose -f deploy/compose.yaml up -d
docker compose -f deploy/compose.yaml ps -a
docker compose -f deploy/compose.yaml logs --tail 5 broker
```

Nginx 挂载 `frontend/dist`，将 `/api/` 转发到宿主机的 `8081` 端口。等待 MySQL 和 Redis 显示 `healthy`，确认 NameServer 正在运行，Broker 日志出现 `boot success`。Java 后端在第 4 步单独启动。

**首次启动时，先创建订单和站内信主题，再启动后端。** 如果等到第一条消息发出时才自动创建主题，首笔订单可能需要等待超时补单，首批站内信也可能延迟到下一次重试。已有这两个主题的环境可跳过。

```powershell
foreach ($topic in 'voucher-order-topic', 'hmdp-notification-inbox') {
    docker compose -f deploy/compose.yaml exec -T broker sh mqadmin updateTopic -n namesrv:9876 -b 127.0.0.1:10911 -t $topic -r 4 -w 4
}
```

确认两次输出都包含 `create topic to 127.0.0.1:10911 success`。这里从 Broker 容器内部执行命令，端口对应 [broker.conf](deploy/broker.conf) 中的 `listenPort`。

### 3. 初始化业务表（仅首次使用空库时执行）

Compose 会创建 `hmdp` 数据库。先将 [初始化脚本](src/main/resources/db/hmdp.sql) 复制到容器，再使用 `MYSQL_PASSWORD` 登录。

```powershell
docker compose -f deploy/compose.yaml cp ./src/main/resources/db/hmdp.sql mysql:/tmp/hmdp.sql
docker compose -f deploy/compose.yaml exec mysql mysql --default-character-set=utf8mb4 -u hmdp -p hmdp
```

在 MySQL 提示符下先运行 `SHOW TABLES;`。**脚本包含 `DROP TABLE`，仅在确认数据库为空时执行以下导入。** 已初始化的环境输入 `exit` 后直接跳到第 4 步。旧版支付表结构请先阅读 [免费领券升级脚本](deploy/upgrade-voucher-wallet.sql) 的备份说明。

```sql
SOURCE /tmp/hmdp.sql
SELECT id, title FROM tb_voucher WHERE shop_id = 1;
exit
```

查询应返回一张「50元代金券」。后端启动时会另行执行 [notification.sql](src/main/resources/db/notification.sql) 创建通知相关表。

### 4. 启动后端

```powershell
.\deploy\run-backend.ps1 -Build
```

[启动脚本](deploy/run-backend.ps1) 会读取本地配置、打包后端、启动或复用模拟短信服务，再运行 Spring Boot。保留此终端，等日志出现 `Started HmDianPingApplication` 后再访问首页。已有可用的 JAR 且未修改 Java 代码时，可以省略 `-Build`。

| 入口 | 地址或端口 |
| --- | --- |
| 券券通首页 | [http://127.0.0.1:8080](http://127.0.0.1:8080/) |
| 模拟短信收件箱 | [http://127.0.0.1:8092](http://127.0.0.1:8092/) |
| 商铺分类接口 | [经 Nginx 访问](http://127.0.0.1:8080/api/shop-type/list) · [直连后端](http://127.0.0.1:8081/shop-type/list) |
| MySQL / Redis | `127.0.0.1:3307` / `127.0.0.1:6379` |
| RocketMQ | NameServer `9876`，Broker `10911`、`10909` |

前端开发时可另开终端执行 `npm.cmd --prefix frontend run dev`，访问 Vite 输出的地址。开发服务器将 `/api` 直接转发到后端，`/imgs` 仍通过 Nginx 加载。

## 体验领券

1. 在 [登录页](http://127.0.0.1:8080/login) 输入测试手机号并获取验证码。在 [模拟短信收件箱](http://127.0.0.1:8092/) 按相同号码查询，使用两分钟内有效的验证码登录。收件箱无需认证，仅供本机开发使用。
2. 打开 [103 茶餐厅](http://127.0.0.1:8080/shops/1)，免费领取示例代金券，在 [券包](http://127.0.0.1:8080/wallet) 查看订单。退回未使用的券后，回到商铺可再次领取。
3. 打开 [站内信](http://127.0.0.1:8080/inbox) 查看领券通知。消息异步送达，刚领取时可稍后刷新。

### 发布一张测试秒杀券

初始数据只有普通券。以下命令在**本地模拟邮件模式**下向 1 号商铺发布一张库存为 5、面额为 10 元的秒杀券。每次执行都会新建一张券。活动时间采用北京时间，金额单位为分。

```powershell
$now = [DateTime]::UtcNow.AddHours(8)
$body = @{
    shopId = 1
    title = '10元测试秒杀券'
    actualValue = 1000
    status = 1
    stock = 5
    beginTime = $now.AddMinutes(-1).ToString('yyyy-MM-ddTHH:mm:ss')
    endTime = $now.AddHours(1).ToString('yyyy-MM-ddTHH:mm:ss')
} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8080/api/voucher/seckill' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

刷新商铺页并点击「立即抢购」。领取成功后，券包、站内信和模拟短信收件箱都可以查看结果。要体验上新邮件，请在发布前关注商铺并验证邮箱，详见 [通知模块](deploy/通知模块.md)。

## 秒杀流程

**取得订单号只代表请求已受理。** 前端通过 `GET /voucher-order/seckill/{orderId}` 轮询结果。只有当前用户的订单已落库且状态为已领取时，接口才返回 `CLAIMED`。页面超时不会取消订单。

```mermaid
flowchart TD
    A[抢购请求通过活动校验] --> B{该券是否正在校准或处理排队请求}
    B -->|是| C[按券写入 Redis Stream]
    B -->|否| D[发送 RocketMQ 半消息]
    C --> M[恢复后依次检查队首请求]
    M -->|仍可领取| D
    M -->|已售罄或资格失效| N[记录结果并出队]
    D --> E[本地事务调用 Lua 校验资格并预扣库存]
    E -->|预扣成功| F[提交消息]
    E -->|未预扣| G[回滚半消息]
    F --> H[消费者在 MySQL 事务中扣库存并写入订单和通知任务]
    H -->|成功| I[清理预扣凭证]
    H -->|系统异常| J[消息重试或超时补单]
    H -->|库存不足等业务失败| K[撤销本次预扣并触发按券校准]
    K --> L[等待在途订单处理完毕后按 MySQL 重建库存和领取标记]
    L -->|有排队请求| M
```

例如，Redis 显示还有 1 张券，MySQL 实际已售罄。若每次落库失败都将 Redis 库存加 1，下一位用户仍会抢到这张不存在的券。项目将失败凭证清理和库存恢复分开，由校准任务按数据库记录恢复可售数量。队列保证的是预扣顺序，订单提交和通知送达仍可异步完成。

## 核心设计与源码

| 场景 | 实现要点 | 阅读入口 |
| --- | --- | --- |
| 高并发秒杀 | Lua 原子校验库存和领取资格、记录预扣凭证。事务回查仅读取预扣归属，避免二次扣减。 | [事务监听器](src/main/java/com/hmdp/service/impl/VoucherOrderTransactionListener.java) · [预扣脚本](src/main/resources/seckill.lua) |
| 订单恢复 | Redis ZSet 记录预扣时间。正常消费、定时补单和死信处理共用用户与券维度的 Redisson 锁，处理前核对订单和凭证。 | [补偿服务](src/main/java/com/hmdp/service/impl/VoucherOrderCompensationService.java) · [超时扫描](src/main/java/com/hmdp/service/impl/VoucherOrderCompensationScanner.java) |
| 库存校准 | 异常触发与定时对账结合，只暂停对应券的新预扣。恢复时由 Lua 校验队首，原子完成预扣和出队。 | [校准服务](src/main/java/com/hmdp/service/impl/VoucherStockReconciliationService.java) · [排查手册](deploy/秒杀库存校准.md) |
| 退券重领 | 唯一索引覆盖 `(user_id, voucher_id, claim_slot)`。虚拟生成列仅在退券时为 `NULL`，其余状态为 `1`，保留退券历史并限制重复领取。 | [表结构](src/main/resources/db/hmdp.sql) · [退券服务](src/main/java/com/hmdp/service/impl/VoucherReturnService.java) |
| 多渠道通知 | 站内信由独立 MQ 消费组投递。短信和邮件按模板隔离线程池，上新邮件校验订阅与邮箱绑定，对同一收件人的相同内容做 5 分钟去重。 | [通知模块源码](src/main/java/com/hmdp/notification) · [投递与重试](deploy/通知模块.md) |
| 商铺缓存 | 空值缓存拦截无效查询，逻辑过期后异步重建。重建任务跨线程传递 UUID，Lua 校验锁归属后再释放。 | [CacheClient](src/main/java/com/hmdp/utils/CacheClient.java) · [问题复盘](deploy/缓存锁与秒杀库存问题复盘.md) |

## 测试与排查

以下命令分别运行后端单元测试、模拟短信服务测试，以及前端类型检查和生产构建。后端命令排除了依赖外部服务的测试。

```powershell
mvn.cmd '-Dtest=!*HmDianPingApplicationTests,!*RocketMqCommunicationTest,!*IntegrationTest' test
node --test mock-sms/server.test.mjs
npm.cmd --prefix frontend run build
```

库存校准与退券集成测试需要 MySQL 和 Redis，环境变量及测试范围见 [回归测试说明](deploy/秒杀库存校准.md#回归测试)。

| 现象 | 检查方法 |
| --- | --- |
| 首页空白或接口返回 502 | 确认 `frontend/dist/index.html` 已生成。分别访问上面的两个商铺分类接口，检查后端启动日志及 Nginx 到 `host.docker.internal:8081` 的连接。 |
| Broker 首次启动后退出 | 若新卷目录归 `root` 所有，执行第 2 步的目录授权命令，再运行 `docker compose -f deploy/compose.yaml up -d broker`。 |
| 脚本提示 `An older Mock SMS instance` | 检查 [模拟短信健康接口](http://127.0.0.1:8092/health)。若服务名为 `hmdp-mock-sms` 且缺少 `statusLookup: true`，先停止旧版模拟短信进程，再运行启动脚本。 |
| 启动后提示缺少业务表 | 确认应用连接的是 `3307` 上的 `hmdp` 库。用 `SHOW TABLES;` 检查业务表，已有数据时不要重复导入初始化脚本。 |
| 秒杀结果持续为 `PENDING` | 先查券包和消费者日志，再按 [排查积压](deploy/秒杀库存校准.md#排查积压) 检查预扣凭证和队列。不要手动累加库存。 |

结束开发时，在后端终端按 `Ctrl+C`，再执行 `docker compose -f deploy/compose.yaml stop` 停止容器并保留数据。模拟短信服务是独立的 Node.js 进程，后续运行启动脚本会复用它。

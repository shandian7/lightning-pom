# Runbook：容量规划

**适用**：运维评估一台控制面能扛多少租户/runner/并发，以及磁盘该配多大。**不适用**：压测结论（本文件是
从配置读出的**静态上限与增长来源**，不代表吞吐能力；soak 尚未执行，见清单第 3 项）。

数字全部来自各服务 `src/main/resources/application.yml`、`application-cluster.yml` 与
`next-runner` 的启动参数，改动时以代码为准。

## 1. 控制面单实例上限（读配置得出）

| 维度 | 值 | 配置项 |
| --- | --- | --- |
| 数据库连接池（SQLite） | **1** | `spring.datasource.hikari.maximum-pool-size` |
| 数据库连接池（cluster/MySQL 或 PostgreSQL） | 10 | `application-cluster.yml` |
| 会话空闲超时 | 8h | `LIGHTNINGPOM_SESSION_TIMEOUT` |
| 审计链写入模型 | 单写者 + 冲突重试 | 同上 pool=1 / MySQL 或 PostgreSQL 10 |
| 终端：每用户 / 每租户 | 2 / 8 | `lightningpom.terminal.max-per-user` / `max-per-tenant` |
| 终端：空闲 / 最长 | 600s / 14400s（4h） | `idle-timeout-seconds` / `max-duration-seconds` |
| 传输块大小 | 128 KiB | `lightningpom.transfer.chunk-bytes` |
| 单文件上限 | 256 MiB | `lightningpom.transfer.max-file-bytes` |
| 暂存盘上限 | 1 GiB | `lightningpom.asset.files.staging-max-bytes` |
| 归档并发 | 2 | `lightningpom.asset.files.max-concurrent-archives` |
| 部分传输保留 | 4h | `lightningpom.transfer.expiry-hours` |
| 控制面日志 | 20 MiB × 30，总 1 GiB | `logging.logback.rollingpolicy` |

cluster 任务面（多实例共享）：扫描间隔 100ms、单次认领 32、消费工作线程 64、租约 30s、待处理命令上限 256、
任务保留 24h（`application-cluster.yml`）。这些决定的是**整个集群**的任务吞吐，不是单实例。

### 1.1 单机最低规格建议

下表按仓库交付的容器限额折算（`compose.yaml` / `compose-cluster.yaml`），是**最低资源门槛**，不是吞吐承诺：

| 形态 | 组成 | 内存下限 | CPU 下限 | 推荐 |
| --- | --- | --- | --- | --- |
| standalone 控制面 | 8 个 JVM × 1 GiB | 8 GiB | 2 vCPU | 4 vCPU / 12 GiB（留出构建、日志与页缓存余量） |
| standalone + agent/runner | 控制面 + 2 × 512 MiB | 9 GiB | 2 vCPU | 4 vCPU / 12 GiB |
| cluster 控制面 + 数据库 | 8 个 JVM + MySQL 或 PostgreSQL 1 GiB | 9 GiB | 4 vCPU | 8 vCPU / 16 GiB 起，按副本数与库负载上调 |

磁盘另计：数据库、制品保留期、备份、八个服务各约 65 MB 的 AppCDS 归档（合计约 0.5 GB，见
[deployment §2.1](deployment.md)）与 2 GiB 余量（见 §3）。内存不足时先裁并发与制品保留，不要靠调小
JVM 堆硬塞——SQLite 单写者与导出/备份峰值仍需要余量。本地评测可用 `tools/standalone-up.sh`
（默认每个 JVM 堆上限 512 MiB，见 [ADR 0013](../adr/0013-standalone-orchestration-and-footprint.md)）。

### 1.2 网关后置读路径的参考读数（可复现）

没有专用压测环境时，可用 `tools/soak-test.mjs` 对着网关（控制台真实入口）取一组可比读数：

```bash
bash tools/standalone-up.sh up
node tools/soak-test.mjs --base http://127.0.0.1:18081 \
  --login admin --password '...' --duration 60 --concurrency 4 --think-ms 50
```

2026-12-28 在 14 核 / 48 GiB 的 macOS 开发机（8 个 JVM 同机、SQLite）测得：

| 并发 | 吞吐 | p50 | p95 | p99 | 备注 |
| --- | --- | --- | --- | --- | --- |
| 4（50ms think） | 68 req/s | 6.3ms | 11.8ms | 13.5ms | 控制台空闲时的读形态 |
| 16（无 think） | 2,137 req/s | 4.4ms | 7.3ms | 9.9ms | |
| 32（无 think） | 2,197 req/s | 4.4ms | 7.0ms | 8.3ms | 吞吐已进入平台区 |

读的是 `/api/v1/session` 与 `/api/v1/sessions?current=1&size=20`，全部 200。**注意**：并发超过 10 时，
每 worker 各自登录会撞上同源在途登录上限（见[故障排查](troubleshooting.md) §2），报出的
`login -> 401` 属于限流而非读路径故障；这组数因此代表"约 10 个已登录会话持续读"的形态。

`tools/soak-test.mjs` 还支持 `--routes`（逗号分隔的已认证 GET 路径）以读其它代理面。2026-12-28 在
`LIGHTNINGPOM_INTERNAL_SIGNED_ONLY=true` 的同一 8 服务 standalone 栈上，对
`/api/v1/pipelines?current=1&size=20`、`/api/v1/audit/tail?limit=20`、`/api/v1/ops/summary` 跑 8 秒 /
4 worker / 50ms think：**538 req/s 总计 67.1 req/s，p50 8.6ms、p95 11.9ms、p99 12.8ms，全部 200**。
这三条分别经过 gateway→pipeline-build、gateway→audit-service 的签名内部调用与网关本地 ops 读面。

### 1.3 专项路径参考读数（可复现）

以下脚本都只依赖 Node 与已在运行的 standalone 栈（建议用一次性 `STANDALONE_HOME` 并设
`LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE=false`），输出 p50/p95/p99 并带可选门禁；在
`LIGHTNINGPOM_INTERNAL_SIGNED_ONLY=true` 下同样跑通（内部调用走签名令牌）。

| 场景 | 命令 | 2026-12-28 开发机读数（8 JVM 同机 / SQLite） |
| --- | --- | --- |
| AI 聊天 SSE | `node tools/sse-baseline.mjs --login admin --password ... --requests 24 --concurrency 4 --chunks 8`（脚本自起本地 OpenAI 兼容 stub 并配置租户 `AI_*` 变量） | 24 流 / 144 事件 + 24 done，**0 错误**；首事件 p50 18.1ms / p95 98.4ms，结束 p50 18.1ms / p95 98.4ms / p99 98.5ms（覆盖 gateway→aigc→stub 全链） |
| 流水线触发 | `node tools/pipeline-baseline.mjs --login admin --password ... --requests 16 --concurrency 4`（每个请求预建独立 APPROVAL-only 管线，`POST /api/v1/pipelines/{id}/runs` 后立即取消，结束后删除） | 16 次 MANUAL 触发，**0 错误**；触发受理 p50 9.3ms / p95 10.8ms / p99 10.8ms |
| WS 会话 + 文件传输 | `node tools/agent-baseline.mjs --login admin --password ... --uploads 12 --size-bytes 262144`（API 签一次性入网码、拉起 `next-agent` 连网关会话，12 次上传 + 下载 256 KiB 并校验字节数） | WS 会话建立（入网码兑换 → HELLO → 网关可见）**430.1ms**；上传 p50 28.5ms / p95 75.0ms / p99 75.0ms，下载 p50 22.5ms / p95 36.5ms / p99 36.5ms，**0 错误** |

这些是**单机参考值**，用于回归对比，不是容量承诺；门禁阈值可用脚本自带的 `--max-*-p95-ms` /
`--max-error-rate` 按部署调紧。SSE 脚本会拒绝覆盖已有 `AI_*` 租户变量（除非 `--overwrite-tenant-variables`），
不会改动既有租户配置。

## 2. runner 与 agent

- **一个 runner 同时只跑一个构建**：`RunnerDaemon` 持有一条会话，构建在会话上串行执行。要 N 个并发构建，
  就上 N 台机器/N 个 runner，而不是调大某个参数。
- runner 心跳间隔由控制面下发（默认 15s，`lightningpom.agent.heartbeat-interval-millis`）。
- runner 数据目录布局：`build/`（工作区，每次 clone 前清空）+ `artifacts/`（发布阶段要拉取的制品树，
  对外暴露为 serve-only 文件根）+ 身份密钥。
- runner 的可执行依赖按需在本地：`svn`（否则 SVN 构建如实答 `SVN_UNAVAILABLE`）、Docker daemon
  （否则容器构建答 `DOCKER_UNAVAILABLE`）——能力是探测出来的，缺了不会拒绝启动。
- runner 的构建尝试超时默认 15s（`RunnerSettings.from`），超时以 `TIMED_OUT` 结束；更长任务需要在
  构建定义侧调整超时，不是调 runner。

## 3. 磁盘增长来源

按需要预留的空间从大到小：

1. **制品与工作区**：`runner:data/{artifacts,build}/<configId>/<buildNo>/…`。每次构建成功后，runner 会按该构建配置的
   `retentionDays`（合法区间 1–365 天）清掉本配置下更早的工作区与制品目录（见 `BuildWorkspace.pruneOldRuns`），
   当前构建号不动；`retentionDays<=0` 的历史配置不参与清理。要留更久或更短，改构建配置而不是手工挪文件。
2. **数据库**：SQLite 库 + `-wal`/`-shm`。审计链只追加，日志类增长来自运行记录；WAL 在 checkpoint 后回落，
   但峰值受 `busy_timeout`（默认 5s）内的事务量影响。
3. **备份**：`backups/` 下每个 `.lightningpombak` 约等于一次全库快照大小。**没有保留策略与自动清理**，
   保留多久要自己定。
4. **传输暂存**：`spool/`（pull）与归档 staging，硬上限 1 GiB；超限的请求以 503 拒绝而非排队。
5. **应用日志**：滚动 20 MiB × 30，总 1 GiB 封顶。
6. **run/releases**：pid、升级结果、历史版本目录。旧 release 是回滚前提，确认新版本稳定前不要删。

粗算建议：生产至少按「3 × 数据库稳态 + 全部保留备份 + 制品保留期 + 2 GiB」准备，并给 `/data` 单独挂卷。

## 4. 数据库选择对容量的影响

| | SQLite（standalone） | MySQL（cluster） | PostgreSQL（cluster） |
| --- | --- | --- | --- |
| 写模型 | 单连接、单写者（WAL + `synchronous=NORMAL` + busy_timeout 5s） | 连接池 10，审计链并发追加走冲突重试 | 连接池 10，与 MySQL 相同的审计并发模型 |
| 水平扩展 | 不支持 | 多实例共享同一库 | 多实例共享同一库 |
| 会话存储 | 进程内 | Spring Session JDBC（同一库） | Spring Session JDBC（同一库） |
| 典型瓶颈 | 单个大事务、WAL 峰值 | 连接数、行锁/死锁重试 | 连接数、行锁/死锁重试；知识库 HNSW 构建与写入 |

SQLite 的读写比越高越合适（控制台读多写少）；一旦出现频繁 `SQLITE_BUSY` 或审计重试激增，就是该切
MySQL 或 PostgreSQL 的信号，而不是去调大连接池——单写者是设计约束。

standalone 形态下 8 个 JVM 各自持 1 条连接，但共享同一个 SQLite 文件的写锁，写吞吐仍由单写者串行化；
WAL 配合 `synchronous=NORMAL`（只有 checkpoint 落盘 fsync，异常掉电可能丢最后一次提交但不损坏库）和默认
`busy_timeout=5000`（可用 `LIGHTNINGPOM_DB_BUSY_TIMEOUT_MILLIS` 收紧/放宽）只降低锁竞争失败与提交延迟，
不会把 SQLite 变成多写者。需要写扩展或多实例高可用时切换 MySQL / PostgreSQL。

## 5. 建议监控的指标

- `/actuator/health`、`/actuator/metrics`（Prometheus 可抓 `/actuator/prometheus`，token 可选）。
- 磁盘：`/data` 使用率、`artifacts/`、`backups/`、`spool/`、WAL 文件大小。
- 数据库：连接池活跃数、`SQLITE_BUSY`/审计冲突重试计数。
- 任务面（cluster）：`agent_session_task` 中 PENDING/LEASED 积压、租约过期次数。
- runner 在线数与能力（`build.svn`/`build.docker`）是否符合预期。

## 6. 边界

- 本文件不给 QPS/并发数承诺：§1.2/§1.3 的数字是单机参考读数（开发机同机 8 JVM、SQLite），用于回归对比，
  不等于生产容量结论。
- 终端、传输、归档的数字是**上限**，不是推荐值；按实际使用收紧只会更安全。
- 制品有 `retentionDays`（1–365 天）约束；**备份没有任何保留/清理策略**，容量规划必须给备份单独定纪律。

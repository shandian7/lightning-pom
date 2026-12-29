# Runbook：故障处理

**适用**：值班/运维在出事后定位与处置。每条按「症状 → 排查 → 处置」。平台自检类操作另有专文：
[备份与恢复](backup-restore.md)、[升级与回滚](upgrade-rollback.md)、[证书轮换](certificate-rotation.md)。

## 0. 通用顺序

1. `curl -fsS https://<host>/actuator/health` —— 匿名，200 即进程活着；详情需登录（OWNER/OPERATOR/OBSERVER）。
2. 看日志：控制面 `logs/control-plane.log`（容器在 `/data/logs/lightningpom.log`）；runner 在自身
   `logs/runner.log`；agent 同理。日志级别由 `LIGHTNINGPOM_LOG_LEVEL` 控制。
3. 拿到具体错误码再去对照下面的分类；**先确认状态再动手**，平台不做热恢复。

## 1. 控制面

| 症状 | 排查 | 处置 |
| --- | --- | --- |
| `/actuator/health` 非 200 | 看日志首条异常；`run/` pid 是否存活 | 用 `bin/stop.sh` 停净再 `bin/start.sh`；不要直接 kill -9 |
| 启动即退出、日志无输出 | `JAVA_HOME`/java 是否 ≥25；jar 是否在 `app/`；`current` 指针是否指向存在的 release | 修正环境或用 `bin/use-release.sh <version>` |
| 升级后没起来 | `run/upgrade-result.json` 的 outcome；`current` 指向 | 见[升级与回滚](upgrade-rollback.md) §4 手工回滚 |
| Nacos 不可达拖慢启动 | 日志时间差；`~/logs/nacos/remote.log` 是否在长 | 导入是 `optional:`，可达性不影响服务；若不需要可移除该 profile |
| `LIGHTNINGPOM_FORWARD_HEADERS` 配错 | 客户端地址/scheme 异常、OIDC 回调跑偏 | 仅在可信代理后为 `FRAMEWORK` |

## 2. 登录与会话

| 症状 | 排查 | 处置 |
| --- | --- | --- |
| 登录后立刻掉线 | `LIGHTNINGPOM_COOKIE_SECURE` 是否为 true 而链路有明文段；代理是否丢了 cookie | TLS 终结后保持 `true`；明文部署设 `false` |
| 看不到「使用 OIDC 登录」按钮 | issuer/client-id/redirect-uri 是否三件齐全 | 三者齐备才显示；只配一半会按禁用处理并记日志 |
| 反复要求二次验证 | 会话空闲超时（默认 8h）；MFA 强制策略 | 属预期；缩短风险面可在部署侧收紧 |
| session 表异常 | cluster 下 `spring.session.jdbc.initialize-schema=never`，schema 由 Flyway V45 提供 | **不要**改成 `always`：运行账号被刻意禁止 DDL |
| 开工/重启后一小批登录返回 401，但账号密码没错 | 同源并发登录上限：`LoginThrottle.MAX_FAILURES = 10 / 15min` 是**在途**名额（认证前先占、成功后退还），不是只在密码错时计数；网关后置时 identity 看到的对端地址是网关（`OperatorLoginToken` 有意不信 `X-Forwarded-For`），全站因此共用同一个来源键 | 客户端错峰重试（登录成功不消耗额度，10 个在途名额只约束瞬时并发）；长期方案是把来源键改成受信转发地址，属安全设计变更，需单独评审 |

**同源并发登录的复现口径**：本地 8 服务的 standalone 栈上，同一来源 16 路并发登录有 6 路、32 路有 22 路收到 401（每次恰好 10 路通过），与 `MAX_FAILURES` 的在途名额一致，不是密码错误。手工压测请把登录并发控制在 10 以内，或复用同一会话。

## 3. runner / agent 不在线

统一先查 `logs/runner.log`：

| 症状 | 日志特征 | 处置 |
| --- | --- | --- |
| 完全没有会话 | 启动即报缺 `--server=`，或提示 URL 需含 scheme+路径 | `LIGHTNINGPOM_SERVER` 必须是完整 `wss://host:port/api/v1/agent/session` |
| 注册了但收不到任务 | 已 `session accepted`，但能力不含 `build.svn`/`build.docker` | 装对应引擎（`svn --version`、docker daemon）；缺失时 runner 如实答 `*_UNAVAILABLE` |
| 频繁断开重连 | `session ended; reconnecting`；控制面侧 `AGENT_SESSION_CLOSED` | 查网络/代理：会话靠心跳维持，代理读超时要大于心跳（默认 15s） |
| 控制面日志 `Closing session due to exception` | sendText 失败 | 通常是对端已断；先看 runner/agent 侧同刻日志 |
| 任务积压 | `agent_session_task` 中 PENDING/LEASED 多 | 增加 runner 机器（一个 runner 同时只跑一个构建，见容量文档） |

## 4. 构建失败（按错误码）

| 错误码 | 含义 | 处置 |
| --- | --- | --- |
| `SVN_UNAVAILABLE` | svn 客户端无法到达仓库/认证（含中途断连） | 在 runner 上手工 `svn info <url>` 复现；检查网络/凭据/仓库权限 |
| `DOCKER_UNAVAILABLE` | docker daemon 不可达或镜像构建失败 | 检查 daemon socket 与 `DOCKER_HOST`；构建日志 chunk 在 `BUILD_LOG_CHUNK` |
| `TIMED_OUT` | 超过构建超时（默认 15s）被停 | 延长定义侧超时，或优化命令 |
| `ARTIFACT_UNAVAILABLE` | 构建成功但声明的制品缺失/拉不到 | 先确认命令确实产出文件；再查会话是否在 pull 期间被断开（见 §3）。历史上文件应答帧被误判违规会导致此码，已在白名单修复内覆盖 |
| `QUEUE_EXPIRED` | 排队超出租约 | 查 runner 是否长期不在线，或控制面任务面配置 |
| `CANCELLED` / `ABNORMAL` | 被人为取消 / 非失败类异常 | 查审计链对应动作 |

构建的原始输出看两处：控制面的构建记录（release 流程），以及 runner 的 `logs/runner.log`。

## 5. Pipeline 卡住 / 结果不合预期

| 症状 | 排查 | 处置 |
| --- | --- | --- |
| run 长时间 RUNNING 无阶段推进 | stage row 状态（QUEUED/RUNNING/FAILED）；aggregate 的 attempt/nextRetryAt | 若 stage 未配 retry，失败即终态；配了 retry 但未到 nextRetryAt 属正常等待 |
| 日志出现 `pipeline advancement failed` | 同刻异常堆栈 | 历史上一处观测生命周期缺陷会打断推进（已修复）；仍出现时把堆栈留下，先别重启 |
| 重试用尽后 run FAILED | 每次 attempt 的错误码 | 按 §4 处理首个根因，而不是只看最后一个 attempt |
| 全部阶段成功但 run 非 SUCCEEDED | 各 stage row 是否都 terminal | 属异常，保留 stage 明细与时间线 |

## 6. 数据与磁盘

| 症状 | 排查 | 处置 |
| --- | --- | --- |
| 写入报 `SQLITE_BUSY` | `busy_timeout`（默认 5000ms）内未拿到锁 | 降低并发大事务；持续发生说明该切 MySQL 或 PostgreSQL（单写者是设计约束） |
| 磁盘水位高 | `/data` 下 `artifacts/`、`backups/`、`spool/`、WAL 谁最大 | 制品受构建 `retentionDays`（1–365 天）约束；**备份没有自动清理**，按[容量规划](capacity-planning.md) §3 单独处理 |
| 备份失败 | 备份目录可写性、`LIGHTNINGPOM_SYSTEM_BACKUP_KEY` | 见[备份与恢复](backup-restore.md) |

## 7. 边界（这些不是「再试试」能解决的）

- 恢复接口返回 200 不等于恢复完成：它只解到 staging，必须停机换库（备份 runbook）。
- runner 同时只跑一个构建：加并发靠加机器。
- 日志滚动 20 MiB × 30、总 1 GiB 封顶，超出会被丢弃，排障要趁早取证。

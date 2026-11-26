# Runbook：流水线取消、异常恢复与租约（一期）

**适用**：OWNER / OPERATOR；平台管理员不参与租户业务操作。
HTTP 形状见 `docs/API.md` 的“流水线（一期）”。

## 1. 运行与排障入口

1. 打开“流水线”页，先确认定义已启用且至少一个阶段启用。
2. 手动触发后，运行详情按阶段顺序展示 `QUEUED/RUNNING/SUCCEEDED/FAILED/SKIPPED/CANCELLED/PARTIAL/ABNORMAL`。
3. BUILD 阶段记录 `buildRunId`，RELEASE 记录 `releaseBatchId`，SCRIPT 记录 `scriptRunId/commandRunId`，NOTIFY 记录 `notificationDeliveryId` 与真实 delivery 状态。
4. 日志弹窗使用服务端返回的 `nextSeq` 作为下一次 `afterSeq`；不要根据已读行数自行推算。
5. `ABNORMAL` 只表示控制面已收敛但未能确认后台干净退出，不能当成成功或已取消。

## 2. 主动取消

`POST /api/v1/pipeline-runs/{runId}/cancel` 只登记一次停止意图：

- `QUEUED/RUNNING` 首次取消返回 202 `ACCEPTED`；重复取消返回 200 `CANCELLING`。
- run 已 `CANCELLED/ABNORMAL` 返回 200 `ALREADY_TERMINAL`；`SUCCEEDED/FAILED/PARTIAL` 返回 409 `RUN_NOT_CANCELLABLE`。
- run 不存在、已软删除或跨租户返回 404 `PIPELINE_NOT_FOUND`。
- 以上拒绝都走流水线异常 advice（`@Order(0)`）。若看到 500，说明新错误类型没有登记 handler，属于缺陷而不是预期行为。
- BUILD/SCRIPT 使用带 `runId/stageRunId/attempt/ackToken` 的取消帧，agent 执行 TERM → 宽限 → KILL。
- 只有 `STAGE_EXIT_ACK` 为 `EXITED/ALREADY_EXITED` 且 `descendantsExited=true` 才落 `CANCELLED`。
- 超时、`UNREACHABLE`、后代仍存活或 token 不匹配落 `ABNORMAL`，并写 `pipeline.cancel` 审计。
- 取消前已有 `FAILED` 阶段时终态仍为 `FAILED`；发布已有成功目标时为 `PARTIAL`。
- NOTIFY 不参与进程 ACK；提交前取消则 delivery/stage 为 `CANCELLED`，已提交发送则保留真实 `SENT/DEAD`，stage 记 `CANCELLED_AFTER_SUBMIT`。
- 取消请求后不再调度 finalizer，不自动回滚已发布的文件。

### 2.1 取消后仍是 RUNNING

1. 读 run 的 `cancelRequestedAtEpochMillis/cancelDeadlineAtEpochMillis` 与 stage 的 `cancelAckResult/cancelAckAtEpochMillis`；前者为空表示尚未确认，后者给出确认（含失败确认）的时间。
2. 确认 agent/runner 在线、版本支持 `STAGE_EXIT_ACK(88)`。
3. 查看 agent 日志中的取消与 ACK 发送失败；网络恢复后会由重连对账重发。
4. 超过 deadline 仍无干净 ACK，reconciler 将 run/stage 收敛为 `ABNORMAL/CANCEL_TIMEOUT`，释放活跃槽位。
5. 不要手工把 stage 改成 `CANCELLED`；那会伪造后台已停止的事实。

## 3. 控制面重启与异常恢复

启动时以及每 `lightningpom.pipeline.reconcile-interval`（默认 30 秒），reconciler 会扫描过期租约：

1. 用 fencing token CAS 接管过期 run；旧实例后续写入因 token 不匹配失败。
2. 对进行中的 BUILD/SCRIPT/RELEASE  stage 生成新取消 token 并下发取消帧。
3. run 立即收敛为 `ABNORMAL/STALE_LEASE`，释放 `active_slot`；未开始阶段为 `CANCELLED/RECOVERY`，进行中阶段为 `ABNORMAL`。
4. agent 重连时控制面立即重发该 agent 尚未确认的取消；迟到 ACK 只补 stage 的确认字段和审计，对应 BUILD 的 `build_run` 仍按干净 ACK 落 `CANCELLED`；run/stage 终态不改。
5. runner 永不上线时只能宣称“控制面已收敛且不再调度”，不能宣称后台已停止。
6. 不自动续跑，也不自动重跑；需要新执行时由操作员对原 run 发起 rerun。

### 3.1 runner 主动上报（`STAGE_ACTIVITY`）

runner 在握手成功后立即上报一次，之后每次心跳都上报自己仍在执行的 stage：

- 帧 `STAGE_ACTIVITY(89)` 携带 `activityId` 与 `stages[]`；每项含 `kind`（`BUILD/SCRIPT`）和 `targetId`（build run id 或 command id），收到过停止帧的项另带 `runId/stageRunId/attempt/ackToken`。
- 空列表也是报告：控制面回 `STAGE_ACTIVITY_ACK(90)`，其中 `idle=true` 表示“平台已记录这台机器当前空闲”。心跳间隔内没有报告与报告为空是两件不同的事。
- 控制面记录每个已认证 agent 的最近上报时间；连续两个心跳周期未上报时写 `pipeline.agent.unreported`。同一段失联只审计一次，恢复上报后重新计时。
- 控制面用 `targetId` 反查 `pipeline_stage_run.build_run_id` / `command_run_id`。若 run 已终态而 agent 仍上报该 stage 在执行（恢复后后台尚未确认），立即补发一次带当前 token 的停止帧，并写 `pipeline.cancel` 审计，`outcome=STAGE_REPORTED_RUNNING`。
- 迟到的 `STAGE_EXIT_ACK` 只写 `cancel_ack_at/cancel_ack_result` 与审计，不把 `ABNORMAL` 改成 `CANCELLED`，也不改 stage 状态；`cancel_ack_result` 出现即表示后台退出已确认，可停止显示“未确认”。
- 同一 stage 重复上报不会无限换 token：已有 `cancel_ack_token` 时复用，否则使用稳定的 `late-<stageRunId>`。

### 3.2 租约与 fencing 检查

```sql
SELECT id, definition_id, status, lease_owner_instance_id,
       lease_expires_at_epoch_millis, heartbeat_at_epoch_millis, fencing_token,
       cancel_requested_at_epoch_millis, cancel_deadline_at_epoch_millis,
       error_code, ended_at_epoch_millis
FROM pipeline_run
WHERE tenant_id = ? AND id = ?;

SELECT id, run_id, stage_key, status, timeout_deadline_at_epoch_millis,
       cancel_requested_at_epoch_millis, cancel_ack_token,
       cancel_ack_at_epoch_millis, cancel_ack_result, error_code
FROM pipeline_stage_run
WHERE tenant_id = ? AND run_id = ?;
```

- `heartbeat-seconds` 默认 15 秒，`lease-seconds` 默认 90 秒；续租失败应立即停止推进。
- executor/reconciler 以 `(created_at_epoch_millis,id)` keyset 分页扫描活跃 run，每批 200 条；不要改回无游标的全局 `LIMIT 200`，否则第 200 条之后的运行会被饿死。
- `queue-lease-seconds` 默认 60 秒；超时未认领的 `QUEUED` run 也会收敛为 `ABNORMAL`。
- `cancel-ack-timeout-seconds` 默认 60 秒；不要为了消除告警随意调大，应先确认 agent 是否在线。
- cluster 部署确保各实例使用稳定且可区分的 `lightningpom.pipeline.instance-id`，便于定位旧持有者。

## 4. 阶段 watchdog

- BUILD/RELEASE 超时且无法确认停止：stage `ABNORMAL/TIMEOUT`。
- SCRIPT 已知超时：stage `FAILED/TIMEOUT`。
- NOTIFY 投递超时：delivery `DEAD`，stage 仍 `SUCCEEDED + reason=NOTIFY_DELIVERY_TIMEOUT`；是否影响 run 由 run 快照中的 `deliveryFailureAffectsRun` 决定。
- 阶段引用在运行时消失：`FAILED/REFERENCE_GONE`；RELEASE 上游不是成功 BUILD：`FAILED/UPSTREAM_NOT_BUILT`；解析后的配置超过 64 KiB：`FAILED/STAGE_CONFIG_INVALID`。
- BUILD `UP_TO_DATE`：stage `SKIPPED + reason=UP_TO_DATE`，不会自动复用旧产物。

## 5. 日志与产物

- 日志按 256 KiB 分块，`afterSeq` 游标读取；单阶段默认上限 50 MiB，超出后 `truncated=true`，并追加一条明确的 `log truncated: max bytes per stage reached` 标记。终态阶段恰好读满一页时仍返回 `done=true`，下一页以服务端 `nextSeq` 继续。
- `lightningpom.pipeline.log.retention-days` 默认 30 天，每天 03:00 清理；run 摘要与审计不随日志清理删除。
- 产物索引指向 `artifacts/<configId>/<buildNo>` 与 `manifest.txt`，下载前校验 manifest 和根目录，拒绝路径穿越。
- 产物过期后列表仍显示 `EXPIRED`，manifest/download 返回 410 `ARTIFACT_EXPIRED`；runner 缺失或已撤销也返回同一 410。不要删除索引来“修复”历史。
- runner 侧产物和工作区按 `build_config.retention_days` 清理，与流水线日志保留是两套策略。

## 6. 指标与告警

至少关注：

- `pipeline_run_total{status}`
- `pipeline_stage_duration_seconds{kind,status}`
- `pipeline_queue_wait_seconds`
- `pipeline_lease_recovered_total`
- `pipeline_cancel_ack_timeout_total`

`pipeline_lease_recovered_total` 持续增长时检查实例时钟、数据库锁等待和 agent 心跳；`pipeline_cancel_ack_timeout_total` 增长时检查 agent 版本、网络与进程树 ACK。

## 7. 特性开关

- `lightningpom.pipeline.enabled=false`：关闭 pipeline 控制器与执行组件，权限快照过滤 `pipelines` 页面和按钮，API 返回 404。
- V118–V120 迁移仍执行；重新打开开关不需要回滚数据库。
- 关闭开关不会取消已经存在的 run 数据库事实，但控制面不再推进它们；重新打开后由 reconciler 按租约规则收敛。

## 8. 明确不做

- 不自动续跑、不自动重跑、不把 `ABNORMAL` 显示为已取消。
- 不采集 SCRIPT stdout/stderr 原文，只记录生命周期与摘要。
- 不支持 cron/webhook、审批、并行阶段、多上游 RELEASE 或模板市场。
- 不因日志/产物清理删除 run 历史，不手工篡改 fencing token 或取消 ACK 字段。

# Runbook：流水线取消、异常恢复、租约与企业准入（二期 + 三期 3E）

**适用**：OWNER / OPERATOR；平台管理员通过 `MANAGE_PIPELINE_QUOTA` 管理全局配额与队列。
HTTP 形状见 `docs/API.md`；v2 执行器、可视化工作台、跨租户授权/模板与企业准入已交付至 3E.3。

## 1. 运行与排障入口

1. 打开“流水线”页，先确认定义已启用且至少一个阶段启用。
2. 手动触发后，运行详情按阶段顺序展示 `QUEUED/RUNNING/SUCCEEDED/FAILED/SKIPPED/CANCELLED/PARTIAL/ABNORMAL`。
3. BUILD 阶段记录 `buildRunId`，RELEASE 记录 `releaseBatchId`（v2 同时记录有序 `releaseBatchIds`），SCRIPT 记录 `scriptRunId/commandRunId`，NOTIFY 记录 `notificationDeliveryId` 与真实 delivery 状态。
4. 并行组按 barrier 展示；SCRIPT fan-out 的父阶段只汇总，逐 agent 子阶段各有独立日志和取消 ACK。
5. 日志弹窗使用服务端返回的 `nextSeq` 作为下一次 `afterSeq`；不要根据已读行数自行推算。
6. `ABNORMAL` 只表示控制面已收敛但未能确认后台干净退出，不能当成成功或已取消。

## 2. 主动取消

`POST /api/v1/pipeline-runs/{runId}/cancel` 只登记一次停止意图：

- `QUEUED/RUNNING/PAUSED` 首次取消返回 202 `ACCEPTED`；重复取消返回 200 `CANCELLING`。`PAUSED` 的审批阶段没有进程，直接落 `CANCELLED`，不参与 ACK 等待。
- run 已 `CANCELLED/ABNORMAL` 返回 200 `ALREADY_TERMINAL`；`SUCCEEDED/FAILED/PARTIAL` 返回 409 `RUN_NOT_CANCELLABLE`。
- run 不存在、已软删除或跨租户返回 404 `PIPELINE_NOT_FOUND`。
- 以上拒绝都走流水线异常 advice（`@Order(0)`）。若看到 500，说明新错误类型没有登记 handler，属于缺陷而不是预期行为。
- BUILD/SCRIPT 使用带 `runId/stageRunId/attempt/ackToken` 的取消帧，agent 执行 TERM → 宽限 → KILL。
- 只有 `STAGE_EXIT_ACK` 为 `EXITED/ALREADY_EXITED` 且 `descendantsExited=true` 才落 `CANCELLED`。
- 超时、`UNREACHABLE`、后代仍存活或 token 不匹配落 `ABNORMAL`，并写 `pipeline.cancel` 审计。
- 取消前已有 `FAILED` 阶段时终态仍为 `FAILED`；发布已有成功目标时为 `PARTIAL`。
- NOTIFY 不参与进程 ACK；提交前取消则 delivery/stage 为 `CANCELLED`，已提交发送则保留真实 `SENT/DEAD`，stage 记 `CANCELLED_AFTER_SUBMIT`。
- RELEASE v2 逐批次取消；只有全部批次确认停止后才 ACK，任一已有目标成功则 stage/run 落 `PARTIAL`。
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

- v2 BUILD/SCRIPT/RELEASE 超时先发起取消并等待 ACK；干净 ACK 落 `FAILED/TIMEOUT`，按持久化策略重试。取消无法确认时落 `ABNORMAL/CANCEL_TIMEOUT`，不伪装成可重试超时，也不运行 finalizer。
- v1 BUILD/RELEASE 超时且无法确认停止：stage `ABNORMAL/TIMEOUT`；SCRIPT 已知超时：stage `FAILED/TIMEOUT`。
- NOTIFY 投递超时：delivery `DEAD`，stage 仍 `SUCCEEDED + reason=NOTIFY_DELIVERY_TIMEOUT`；是否影响 run 由 run 快照中的 `deliveryFailureAffectsRun` 决定。
- APPROVAL 以 `pipeline_approval.deadline_at` 为准，超时落 `FAILED/APPROVAL_TIMEOUT`，不按普通 RUNNING stage watchdog 处理。
- 阶段引用在运行时消失：`FAILED/REFERENCE_GONE`；RELEASE 上游不是成功 BUILD：`FAILED/UPSTREAM_NOT_BUILT`；解析后的配置超过 64 KiB：`FAILED/STAGE_CONFIG_INVALID`。
- BUILD `UP_TO_DATE`：stage `SKIPPED + reason=UP_TO_DATE`，不会自动复用旧产物。

## 5. 日志与产物

- 日志按 256 KiB 分块，`afterSeq` 游标读取；单阶段默认上限 50 MiB，超出后 `truncated=true`，并追加一条明确的 `log truncated: max bytes per stage reached` 标记。终态阶段恰好读满一页时仍返回 `done=true`，下一页以服务端 `nextSeq` 继续。
- SCRIPT 二期通过 `COMMAND_OUTPUT(91)` 采集 stdout/stderr；输出先于 `COMMAND_RESULT` 和取消 ACK 写完，避免取消后丢尾部日志。输出可能包含脚本主动打印的敏感内容，只授 `READ_PIPELINE_DETAILS`，并按日志保留策略清理。
- `lightningpom.pipeline.log.retention-days` 默认 30 天，每天 03:00 清理；run 摘要与审计不随日志清理删除。
- 产物索引指向 `artifacts/<configId>/<buildNo>` 与 `manifest.txt`，下载前校验 manifest 和根目录，拒绝路径穿越。
- 产物过期后列表仍显示 `EXPIRED`，manifest/download 返回 410 `ARTIFACT_EXPIRED`；runner 缺失或已撤销也返回同一 410。不要删除索引来“修复”历史。
- runner 侧产物和工作区按 `build_config.retention_days` 清理，与流水线日志保留是两套策略。

## 6. 定时、Webhook 与审批

- CRON 使用 IANA 时区；`next_fire_at` 到期后由数据库 `claim_token` 认领。错过 `lightningpom.pipeline.trigger.misfire-grace-seconds`（默认 60 秒）只记一次 `MISSED`，不补跑。
- Webhook 密钥只在创建/轮换时返回一次；签名覆盖 `timestamp + "." + body`，时间窗 5 分钟。`X-LightningPom-Event-Id` 是 replay/幂等键，重复请求返回 401 `PIPELINE_HOOK_REPLAY`，超过最小间隔返回 429。
- 审批进入 `WAITING_APPROVAL` 时 run 为 `PAUSED`，租约延到审批截止时间加宽限；批准恢复 `RUNNING`，拒绝或超时强制 `FAILED`。
- 只有 `pipeline_approval.approver_ids_json` 中的用户且具有 `APPROVE_PIPELINES` 才能决定；403 `APPROVAL_DENIED` 与 409 `APPROVAL_NOT_PENDING` 不应通过重试绕过。

## 7. 多上游发布与模板库

- RELEASE v2 的每个上游 BUILD 必须成功且存在产物索引；每个上游展开为一个独立发布批次，`releaseBatchIds` 顺序与 `upstreamStageKeys` 一致。
- 多批次任一 `FAILED` 则阶段失败，任一 `PARTIAL` 则阶段部分成功；取消逐批次确认，不把“已请求停止”当作“已停止”。
- 模板严格租户内隔离；实例化会重新校验 build/script/agent/channel 引用。引用消失时拒绝实例化，不静默复用旧快照。

## 8. 三期 DAG、条件、审批与重试（3C 已交付）

- v2 使用 `formatVersion=2` 与 `dependsOn`；运行拓扑在触发时冻结，运行期不得改图。
- `ALL` 等所有依赖终态；边条件与阶段条件在满足汇聚后求值。`ANY/QUORUM` 达到阈值立即放行；`cancelRemaining=true` 时未启动依赖记 `SKIPPED/JOIN_SHORT_CIRCUIT`，RUNNING 依赖走取消 ACK。
- 条件表达式错误 fail closed，阶段记 `FAILED/EXPRESSION_ERROR`；不要通过修改数据库绕过表达式校验。阶段级 `when` 在实例创建前求值，不能引用 `matrix.*`/`repeat.*`；矩阵轴、循环条件、输出与并发 key 可使用实例上下文。
- 自动重试的 `next_retry_at_epoch_millis` 由服务端持久化；每个 attempt 的日志、产物独立。矩阵/循环输出按输出声明聚合，`repeat.collect` 指定列表汇总的已声明输出。人工单阶段重试使用独立接口，不重置上游，也不覆盖旧 attempt。
- `ABNORMAL` run 不自动续跑；重试耗尽后保留全部 attempt，聚合行落终态。
- PIPELINE 审批先 drain 在途阶段再暂停；BRANCH 审批只暂停传递后代，run 保持 RUNNING。quorum 使用 `pipeline_approval_vote` 每人一票与 CAS 终态，迟到投票只追加审计。
- 人工重试：`POST /pipeline-runs/{runId}/stages/{stageRunId}/retry` 必带 `idempotencyKey`；只接受终态聚合行，活跃传递后代返回 409。终态 run 先回到 QUEUED 由执行器重新领取，目标与后代 aggregate 重置，旧 attempt/日志/产物保留。矩阵可传 `instanceKey/targetKey` 只重试一个实例。

## 9. 三期队列、资源锁与配额（3E.3 已交付）

- v2 等待准入的 `QUEUED` run 不占定义活跃槽位；`RUNNING/PAUSED/CANCELLING` 才占槽。v1 保持原占槽规则。
- run/stage 准入同时写入 `pipeline_queue_item`，状态为 `WAITING/CLAIMED/ADMITTED/EXPIRED/CANCELLED`；claim 过期可重领，admit 使用 token CAS。
- 排序为优先级 0–9、租户权重、FIFO；每等待 `lightningpom.pipeline.queue.aging-seconds`（默认 300 秒）提升一级有效优先级，避免单租户长期饿死其他租户。
- 租户默认 50 runs / 200 stages，全局默认 500 / 2000；策略位于 `pipeline_concurrency_policy`，平台管理员通过 `/api/v1/pipeline-admin/limits` 乐观版本修改。
- 阶段 `concurrencyKey` 在启动到终态期间持有 `pipeline_resource_lock`；未声明 key 时使用 `stage:<stageKey>`，持有上限取定义 `maxActiveStages`（未声明并发策略时默认 1），终态统一释放。
- `onLimit=SKIP/FAIL` 分别落 `CANCELLED/QUEUE_SKIPPED` 与 `FAILED/PIPELINE_CONCURRENCY_LIMIT`；`QUEUE` 继续等待。租户队列默认上限 1000，满时返回 409 `PIPELINE_QUEUE_FULL`。
- 平台管理员可查看 `/api/v1/pipeline-admin/queue`，用 `admit/expire` 人工放行或过期；两者都写审计。自动过期/取消同样记录 `pipeline.queue.expire/cancel`。
- 控制面在「流水线 → 准入队列与配额」提供同一管理区：按租户/状态筛选 run/stage 队列、填写审计原因后人工放行/过期，并按乐观版本调整租户/定义/全局配额；非平台管理员即使手输路由也只会看到拒绝提示。
- 排查“一直 QUEUED”时依次检查依赖/join、失败门禁、审批 barrier、阶段槽位、租户/全局配额、资源锁、队列权重与 TTL。

## 10. 三期链、跨租户授权与模板共享（3B.2 / 3E.1 / 3E.2 已交付）

- 同租户链使用事务 outbox；上游终态只入队一次，下游 run 幂等键为 `chain:<eventId>`。补扫按 `(ended_at,id)` keyset 推进，单条写入失败不会饿死后续运行。
- 下游忙时按链配置 `SKIP` 或 `QUEUE`；`SKIP` 不排队、不影响上游。链事件过期记 `CHAIN_STALE`，避免停机后补跑风暴。
- 每条链的 `queueTtlSeconds` 同时约束事件与排队 run，默认 3600 秒；每个下游定义最多 100 个排队 run，链深最多 16。
- 保存时检查含 disabled 边的租户内环、每上游 8 条出边和每下游 32 条入边；运行期再沿 `parent_run_id/root_run_id` 防环。
- `GET /api/v1/pipeline-runs/{runId}/chain-events` 返回 `PENDING/CLAIMED/STARTED/SKIPPED/FAILED`、原因、尝试次数和下游 run；排查“没触发”先看事件 reason，再看链/定义启停、TTL、深度和队列。
- 链审计动词为 `pipeline.chain.create/update/delete/dispatch/skip/fail`；行为人统一为操作者或 `system:pipeline-chain`，dispatch/skip/fail 以事件 id 为对象。
- 跨租户链由 3E.1 交付且默认关闭（`lightningpom.pipeline.cross-tenant.enabled`）。派发前同时校验双方 grant、scope、有效期与启用状态；撤销只阻止未来触发。无授权/过期分别记 `SKIPPED/GRANT_REQUIRED|GRANT_EXPIRED`，保存链时返回 `PIPELINE_GRANT_REQUIRED|EXPIRED`(403)。
- `READ_ARTIFACT/READ_LOG` 是显式 scope；默认只共享状态/原因，不共享日志、产物或密钥。
- 跨租户模板共享由 3E.2 交付且默认关闭（`lightningpom.pipeline.cross-tenant.templates.enabled`）。共享行存于模板所有者租户，接收方按 `grantee_tenant_id` 批准；任一方撤销立即停止未来实例化，已实例化定义不受影响。
- `GET /api/v1/pipeline-templates/{id}` 对接收方只返回可移植视图：`{{resource:<stage>.<field>}}` 与 `{{secret:<stage>.<name>}}` 占位符，不含所有者租户 id、真实资源 id、secret 引用或运行历史。APPROVAL/PIPELINE 阶段引用租户内人员或定义，保存共享时即拒绝。
- 实例化请求的 `resourceBindings` 必须精确覆盖全部占位符，且每个 `BUILD_CONFIG/SCRIPT/AGENT/CHANNEL/SECRET` 都属于接收方租户；缺失、重复、越权或类型不符返回 `PIPELINE_TEMPLATE_BINDING_INVALID`(422)。单模板最多共享给 50 个租户。
- 共享审计动词为 `pipeline.template.share/approve/revoke`；实例化由定义创建路径记 `pipeline.template.instantiate`，所有者侧在共享 id 上记 `outcome=instantiate`。

### 10.1 跨租户子流水线执行

- 新提交前同时校验 A 租户 OUTBOUND 与 B 租户 INBOUND 的 `CALL` grant；创建事务内按租户/ grant id 固定顺序加锁并复检。run 创建后撤销或过期只阻止新提交，不取消已有子 run。
- 子 run 的 `tenant_id` 为 B，`parent_run_id/root_run_id/parent_stage_run_id` 不指向 A；跨租户关系以 `pipeline_cross_tenant_run_link` 为权威，`pipeline_stage_run.sub_run_id` 只是兼容缓存。
- SYNC 在父阶段观察事务内映射 outputs/artifact references 并标记 link `APPLIED`；ASYNC 父阶段提交即成功，结果由 link 的 `PENDING/CLAIMED/APPLIED/FAILED`、30 秒 lease 与 token CAS 回传。
- `pipeline_cross_tenant_artifact_link` 只保存 B 产物引用，不复制产物、不把 B 产物伪装成 A 产物；本批不新增跨租户 RELEASE 自动投递或代理下载。
- 取消父 run 时，core 取消树与 cancellation dispatcher 都按 link 找到 B 子 run；`cancelChildren=false` 保持不级联。取消不重新校验 grant。
- 父图只在调用方具有双边 `READ_STATUS` 时返回子 run 跳转字段；摘要 outputs 还需双边 `READ_OUTPUT`。`CALL` 不隐含任何读权限。
- ASYNC 回传失败先查 link 的 `state/attempts/next_attempt_at_epoch_millis/claim_expires_at_epoch_millis/last_error`。临时失败按退避重试，超过 8 次标记 `FAILED`，父图显示 `SUBPIPELINE_CALLBACK_FAILED`；不要手工改成 `APPLIED`，outputs 与 artifact references 必须同事务应用。
- 关注 `pipeline_cross_tenant_subrun_total{status}`、`pipeline_cross_tenant_replay_retry_total`、`pipeline_cross_tenant_replay_failed_total` 与 `pipeline_scheduler_tick_seconds`。
- 回滚时先关闭 `lightningpom.pipeline.cross-tenant.enabled`：拒绝新跨租户提交，已有 link 的观察、回放与取消继续；V142 只新增表，旧代码会忽略，不需要 drop 迁移。

## 11. 三期矩阵、循环、子流水线与干跑（3C 已交付）

- 矩阵/循环复合 `instanceKey` 包含阶段、轴值、迭代索引与 target；恢复时不得重新计算成另一组键。矩阵展开与 FOR_EACH 列表在阶段就绪时冻结，WHILE 逐轮推进并把下一实例追加到父行计划。
- 父聚合行不执行用户动作；每个实例/attempt 独立日志与产物。矩阵/循环取消时停止创建新实例，在途实例全部 ACK。
- SYNC 子流水线等待子 run 终态并映射状态；ASYNC 派发后父阶段立即成功，子 run 终态通过 `pipeline_subrun_event` 的 claim/CAS 回续输出与产物引用，不重新启动父阶段，也不改变已终态父 run。
- 子 run 写入 `parent_run_id/parent_stage_run_id/root_run_id/call_depth`；显式 revision 使用不可变快照。保存时静态检查调用环与深度 ≤8，运行期再沿 lineage 防御。
- SYNC 默认级联取消；ASYNC 默认不级联，只有显式 `cancelChildren=true` 才取消子 run。级联开启时须等子 run 取消 ACK/终态。
- `POST /pipelines/{id}/simulate` 只做预测并保存 24h，不创建 run；`POST /pipelines/{id}/runs` 的 `dryRun=true` 创建 `DRY_RUN` run，所有阶段为 `SKIPPED/DRY_RUN`，不调用阶段网关、不创建子 run、不写日志/产物/链事件、不申请资源锁、不发通知。
- ASYNC 输出未回续时先查子 run 是否终态、`pipeline_subrun_event` 是否 `PENDING/CLAIMED/FAILED`，再查 claim 是否过期；不要手工把事件改成 `APPLIED`，输出与产物引用必须在同一事务应用。
- revision 恢复生成新版本，不覆盖历史；保留策略为最近 100 个且不超过 365 天。

## 12. 三期可视化工作台（3D 已交付）

- 定义编辑器的图位置仅用于当前浏览会话，保存时以 `positionIndex` 与 `dependsOn` 为准；拖动节点不会改变执行语义。
- 拖拽阶段端口建立依赖；框选或 Shift 多选后可复制/粘贴子图，粘贴会重命名阶段并重映射子图内部依赖。撤销/重做覆盖当前编辑草稿。
- 图校验会拒绝重复阶段键、缺失/自依赖和环；服务端保存时仍再次校验，前端校验不是授权边界。
- 版本面板比较两个不可变 revision 的 JSON 快照；恢复会创建新版本，不覆盖历史。
- JSON/YAML 导入创建禁用草稿（4 MiB 上限），导出只包含可移植定义，不包含 secret 明文。模板插入会复制阶段并重新绑定内部依赖。
- 运行图每 5 秒刷新活跃运行；关键路径来自运行快照。节点检查器展示 attempt、实例、耗时、队列/阻塞原因、子 run 与输出；日志和产物继续使用原有权限与游标接口。
- `lightningpom.pipeline.graph-editor.enabled=false` 时定义响应不宣告工作台能力；已有运行图仍可用于排障。

## 13. 指标与告警

至少关注：

- `pipeline_run_total{status,trigger}`、`pipeline_stage_total{kind,status}`、`pipeline_stage_duration_seconds{kind,status}`
- `pipeline_queue_wait_seconds`、`pipeline_queue_depth{tenant}`、`pipeline_concurrency_in_use{scope}`
- `pipeline_scheduler_tick_seconds`、`pipeline_trigger_enqueue_seconds`、`pipeline_cancel_ack_convergence_seconds`
- `pipeline_graph_ready_stages`、`pipeline_graph_blocked_total{reason}`、`pipeline_retry_total{kind,result}`、`pipeline_expression_error_total`
- `pipeline_approval_wait_seconds`、`pipeline_matrix_instances{stage}`、`pipeline_loop_iterations{stage}`
- `pipeline_subrun_total{status}`、`pipeline_chain_event_total{state,reason}`、`pipeline_chain_depth`、`pipeline_chain_dispatch_latency_seconds`
- `pipeline_lease_recovered_total`、`pipeline_cancel_ack_timeout_total`

结构化日志 MDC 包含 `tenantId/runId/stageRunId/attempt/instanceKey/chainId/grantId`；run、stage/attempt、sub-run 与链派发使用同一组关联字段。跨租户读取逐次写 `pipeline.grant.read`，授权过期写 `pipeline.grant.expire`。

告警规则（阈值是初始运维基线，部署后按真实流量调整）：

| 信号 | 初始阈值 | 处置 |
|---|---|---|
| `pipeline_queue_depth{tenant}` | 100 持续 5 分钟告警；500 持续 5 分钟严重 | 检查配额、资源锁与调度 tick；必要时人工放行或扩容 |
| `pipeline_queue_wait_seconds` p95 | 300 秒持续 10 分钟 | 检查租户权重、老化阈值与下游执行能力 |
| `pipeline_scheduler_tick_seconds` p99 | 2 秒持续 5 分钟 | 检查数据库锁等待、队列深度与单 tick 扫描量 |
| `pipeline_trigger_enqueue_seconds` p99 | 5 秒持续 5 分钟 | 检查触发器事务、策略行锁与数据库容量 |
| `pipeline_cancel_ack_convergence_seconds` p99 | 60 秒持续 5 分钟 | 检查 agent 在线状态、ACK token 与进程树退出 |
| `pipeline_chain_event_total{state="FAILED"}` / `EXPIRED` | 5 分钟增量 > 0 | 检查 grant、下游启停、快照与链 TTL |
| `pipeline_expression_error_total` | 5 分钟增量 > 0 | 定位 run/stage 日志，修复快照中的表达式后重跑 |
| `pipeline_approval_wait_seconds` p95 | 300 秒持续 10 分钟 | 检查审批人快照、quorum 与审批 deadline |
| `pipeline_lease_recovered_total` | 5 分钟增量 > 0 | 检查实例时钟、数据库锁等待和 agent 心跳 |
| `pipeline_cancel_ack_timeout_total` | 5 分钟增量 > 0 | 检查 agent 版本、网络与进程树 ACK |

`RUNNING` 且超过 `runTimeoutSeconds` 的 run、`WAITING_APPROVAL` 且超过审批 deadline 的阶段、以及 24 小时内到期的 grant 由数据库巡检告警；指标告警不能替代这三类基于持久状态的检查。

### 13.1 本地容量与 SLO 回归

2026-11-29 在本机 SQLite/React 测试环境完成的可重复测量（不是生产流量分位数）：

| 探针 | 规模 | 实测 p99 / 预算 | 目标 | 结果 |
|---|---:|---:|---:|---|
| `PipelineExecutorChainTest.schedulerTickP99StaysBelowTwoSecondsForAOneHundredStageGraph` | 100 tick，100 阶段/512 边 | 3 ms | < 2 s | 通过 |
| `PipelineExecutorChainTest.triggerEnqueueP99StaysBelowFiveSeconds` | 100 次持久触发入队 | < 1 ms | < 5 s | 通过 |
| `PipelineChainReconcilerTest.chainDispatchP99StaysBelowThirtySeconds` | 100 次链派发 | 1 ms | < 30 s | 通过 |
| `PipelineCancellationDispatcherTest.cancelAckConvergenceP99StaysBelowSixtySeconds` | 100 次 ACK，模拟 1 s 等待 | 1000 ms | < 60 s | 通过 |
| `PipelineGraphEditor.perf.test.tsx` | 100 节点/512 边 | 渲染 < 2 s | < 2 s | 通过 |

容量回归同时覆盖 500 个矩阵实例、1000 条队列分页和 10 万条阶段日志；对应测试为 `PipelineInstancePlannerTest`、`JdbcPipelineAdmissionStoreTest`、`PipelineLogSinkTest`。原始 p99 样本写在 `next-pipeline-build/target/pipeline-{slo,chain-slo,cancel-slo}.tsv`，生产环境仍以 §13 的 Micrometer 计时器上报值为准。

JMH 基线门禁的 5 个既有基准（AES-GCM seal/open、帧编码 encode/decode、脚本渲染）全部在 30% 漂移容忍内；本次相对基线变化为 -5.4%、-5.4%、-10.6%、-16.7%、-29.9%。

## 14. 特性开关

- `lightningpom.pipeline.enabled=false`：关闭 pipeline 控制器与执行组件，权限快照过滤 `pipelines` 页面和按钮，API 返回 404。
- V118–V137 迁移仍执行；重新打开开关不需要回滚数据库。未打开 orchestration/dag 子开关时拒绝新 v2 保存/触发，但已存在 v2 run 继续收敛；子流水线另受 `lightningpom.pipeline.subpipelines.enabled=false` 控制，链另受 `lightningpom.pipeline.chains.enabled=false` 控制，矩阵/循环/高级 join 分别受 `matrix/loops/joins.enabled=false` 控制，图编辑器受 `lightningpom.pipeline.graph-editor.enabled=false` 控制。
- `lightningpom.pipeline.queue.aging-seconds` 默认 300 秒；`lightningpom.pipeline.queue.max-depth` 默认 1000。企业准入复用 pipeline 总开关，不新增需要独立回滚的代码路径。
- 关闭开关不会取消已经存在的 run 数据库事实，但控制面不再推进它们；重新打开后由 reconciler 按租约规则收敛。

## 15. 明确不做

- 不自动续跑、不把 `ABNORMAL` 显示为已取消；自动重试只按 v2 显式策略执行。
- 不做有环图、跨集群调度、无界扇出/循环或运行期任意改图。
- 跨租户链与模板必须双向授权、显式 scope、有效期和可撤销；不提供公开模板市场或跨租户实时引用。
- 不因日志/产物清理删除 run 历史，不手工篡改 fencing token 或取消 ACK 字段。

# Runbook：批量命令、发布取消与文件级回滚（M12）

**适用**：OWNER / OPERATOR；平台管理员不参与租户业务操作。
HTTP 形状见 `docs/API.md` 的“批量命令”“发布取消”“文件级回滚”三节。

## 1. 批量命令（M12-1/2，Q1=A1）

1. 在机器屏勾选 1–200 台，打开“批量命令”抽屉，只选**脚本模板**；不支持临时 argv。
2. `concurrency`（1–10，默认 4）控制同时在跑的目标；派发由后台受限派发器按 DB 行租约填充槽位，**不是**一次全发。
3. `timeoutMillis` 1–1800000（默认 60000）；每台复用现有命令台账与 `retentionDays`。
4. 一台失败不阻断其他目标；批次终态 `SUCCEEDED` / `PARTIAL` / `FAILED` / `CANCELLED`，逐目标行给出各自终态。
5. **取消**只停尚未派发的目标；已在跑的走现有 `command.abort`。不假装撤回已执行的命令。

权限：派发与取消都是 `DISPATCH_COMMAND` / 现有命令动作；审计一条 `command.batch.dispatch` + 每台 `command.dispatch`，取消再写 `command.batch.cancel`。

### 1.1 变量与密钥引用（M15-3）

- **变量**：最多 32 个，名字必须是脚本占位符规则（`[A-Za-z_][A-Za-z0-9_]*`），值 ≤2048。变量是明文，随批次行落库（派发在请求之后，必要时换实例）。
- **密钥引用**：最多 8 个，形状是“占位符 → 资产 id”，不是凭据本身；派发时由单机同一条路径解密。资产必须是密码型，私钥型会被拒绝。
- 同一名字同时出现在两个 map 会在创建时 400；缺占位符/坏值在创建时 400，资产失效则在逐目标派发时记 `error`。
- 审计只记变量/密钥**数量**，不记值；明细值只存在于批次行与派发内存中。
- 需要保密的输入一律走密钥引用；变量列按明文处理，不要填口令。

## 2. 发布取消（M12-3）

`POST /api/v1/build-releases/{id}/cancel` 只**登记停止意图**（202 + 当前批次视图），不 abort 在途传输：

- 未开始的目标 → `CANCELLED`；
- 正在 push 的目标 → 当前文件推完再停；
- 已成功的目标保留；
- 批次终态 `CANCELLED`（零成功）或 `PARTIAL`（有成功也有取消）。

权限复用 `MANAGE_BUILDS`；只有第一次取消写 `build.release.cancel`，detail 只有计数，不写路径/根目录。取消**不自动回滚**；已写入的文件仍会被捕获，因此之后可以回滚。

## 3. 文件级回滚（M12-4）

### 3.1 前提

- 发布时启用了捕获：每次 push 前，目标上**已存在**的文件被 pull 到控制面 spool，记 `REPLACED`（旧摘要/字节/备份引用）；目标上没有的文件记 `CREATED`（回滚删除）。
- **spool 要是共享目录**：备份落在**执行捕获的那个实例**的 spool；cluster 下回滚请求落到别的实例时，备份不可见会按 `ROLLBACK_BACKUP_EXPIRED` 拒绝。部署应把 `lightningpom.transfer.spool-directory` 指向共享存储。
- 保留期跟随该发布的 `retentionDays`；到期整批清理挂在**下一次发布入口**，没有定时器。过期后回滚会 409 并列出缺失文件。
- 零字节旧文件无法被 `FileOpen` 承载，发布捕获阶段就会以 `CAPTURE_FAILED` 让该目标失败，不会留下一行无法恢复的备份。
- 目标 agent 必须认识帧 61/62；旧 agent 的删除请求会 30 秒超时失败。

### 3.2 操作

1. 打开构建屏 → 运行 → 发布历史；只对**已终态**的批次显示“撤销此次发布”。
2. 勾选目标；回显框必须填**选中目标 id 用英文逗号连接**，可用“填入目标 id”按钮。对不上 400 `BUILD_ROLLBACK_CONFIRM_MISMATCH`，目标不属于该发布 400 `BUILD_ROLLBACK_UNKNOWN_TARGET`。
3. 提交后 202；弹窗每 2 秒读 `GET /api/v1/build-releases/{id}/rollbacks`。回滚逐目标、逐文件执行：`REPLACED` 用旧内容 push 回，`CREATED` 删除，顺序与发布相反。
4. 单文件失败只标记该文件 `ROLLBACK_FAILED`，不阻断同目标其余文件；目标全部排空才算成功，任一失败该目标计失败。行状态保留，重复回滚只会处理仍 `PENDING` 的文件。

权限：`MANAGE_RELEASE_ROLLBACK`（OWNER+OPERATOR），菜单按钮 `builds.rollback`；审计 `build.release.rollback`（目标数/文件数），每文件另有 `file.capture` 或 `file.delete`。

### 3.3 已知失败码

| 码 | 含义 |
|---|---|
| `BUILD_RELEASE_NOT_FOUND` | 发布不存在或不属于当前租户（404） |
| `BUILD_RELEASE_STILL_RUNNING` | 发布未终态（409） |
| `BUILD_ROLLBACK_ALREADY_RUNNING` | 同一发布已有回滚在跑（409） |
| `BUILD_ROLLBACK_NOTHING_TO_DO` | 没有仍待回滚的文件（409） |
| `BUILD_ROLLBACK_BACKUP_EXPIRED` | 备份缺失/过期/不在本实例 spool（409） |
| `CAPTURE_FAILED` / `SPOOL_INSUFFICIENT` | 发布目标行失败码：旧内容取不到或 spool 不足；异步发布表现为整批失败，不是同步 409 |

## 4. 验证与排障

```sql
-- 某次发布改了哪些文件、哪些还没回滚
SELECT target_id, relative_path, file_action, rollback_state, old_size_bytes
FROM build_release_file WHERE tenant_id = ? AND batch_id = ? ORDER BY captured_at_epoch_millis;

-- 回滚尝试
SELECT id, status, target_count, succeeded_count, failed_count, requested_at_epoch_millis
FROM build_release_rollback WHERE tenant_id = ? AND batch_id = ? ORDER BY requested_at_epoch_millis DESC;

-- 某次回滚实际选择的目标
SELECT target_id FROM build_release_rollback_target
WHERE tenant_id = ? AND rollback_id = ? ORDER BY target_id;
```

- 备份是否真的在盘上：检查 spool 的 `backups/<releaseId>/<targetId>/<relativePath>`；rollback 行 409 时先确认请求落在哪个实例。
- 发布目标行 `failureReason=CAPTURE_FAILED`：确认目标路径不是链接/目录、agent 版本支持 `NO_SUCH_FILE`。
- 批次一直 `RUNNING`：读 `build_release_batch.cancel_requested` 与逐目标行；取消是意图，终态由 driver 在边界写入。
- 回滚已 `PARTIAL`：重新提交只会重试仍 `PENDING` 的文件；不要手工改 `rollback_state`，那会让链上的事实与行不一致。

## 5. 明确不做

- 不做目录整体快照、不做整机回滚、不做自动回滚/自动重试。
- 不撤回已执行的命令；取消不 abort 当前传输；回滚不删除已成功发布的其他目标文件。
- 不替运维做 MySQL / PostgreSQL 备份；spool 的容量与共享存储由部署负责。
- 批量不做 ad-hoc argv、不做批次级“全部成功才提交”、不把密钥明文存进批次行。

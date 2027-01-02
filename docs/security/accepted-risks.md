# 已接受风险登记（Accepted Risks）

本文件是「隐式权限回落」改造的登记处。`PermissionContext` 对未绑定上下文默认拒绝；唯一保留的回落是**显式命名的后台入口许可**（`legacyEntry("名字", …)`）。archtest（`PermissionFallbackInventoryTest`）强制：主源码中每个 `legacyEntry` 字面量名字都必须出现在本文件的「许可清单」里，且清单里的名字不得悬空。

## AR-2026-12-09-01：后台任务与旧角色表的隐式全租户回落

- **风险**：调度器与后台执行器没有请求主体，过去依赖「未绑定快照即按枚举角色表 + 全租户行域」的隐式回落。MCP 提权链修复后该回落仍是安全不变量的缺口：任何新增长的生命周期线程都可能静默获得全租户读。
- **处置**：保留显式命名许可；请求线程（HTTP/MCP/SSE/WS）未绑定或解析失败一律 fail-closed（ERROR 日志 + `permission_context_missing_total` / `permission_context_invalid_total` 计数）；测试侧由全局扩展默认绑定、`@StrictPermissionContext` 显式 opt-out 并计入 ratchet 清单（`next-archtests/permission-strict-optouts.tsv`）。
- **owner**：LightningPom 仓库维护者（安全方向）
- **复审日期**：2027-03-09（每季度一次；提前触发条件：任一许可退役或新增）
- **许可清单**（名字必须逐一对应代码中的 `legacyEntry` 字面量）：

| 许可名 | 位置 |
|---|---|
| scheduler.agentSessionTaskDispatcher.scan | AgentSessionTaskDispatcher |
| scheduler.agentUpgradeExpiryScheduler.scan | AgentUpgradeExpiryScheduler |
| scheduler.alertEvaluationScheduler.scan | AlertEvaluationScheduler |
| scheduler.auditAnchorScheduler.scan | AuditAnchorScheduler |
| scheduler.buildCancelReconciler.reconcile | BuildCancelReconciler |
| scheduler.buildCronScheduler.scan | BuildCronScheduler |
| scheduler.commandBatchDispatcher.scan | CommandBatchDispatcher |
| scheduler.ipGeoAutoUpdateScheduler.scan | IpGeoAutoUpdateScheduler |
| scheduler.metricHistoryCleanupScheduler.scan | MetricHistoryCleanupScheduler |
| scheduler.monitorCheckScheduler.scan | MonitorCheckScheduler |
| scheduler.pipelineChainOutbox.scheduledScan | PipelineChainOutbox |
| scheduler.pipelineChainReconciler.scan | PipelineChainReconciler |
| scheduler.pipelineChainReconciler.cleanup | PipelineChainReconciler |
| scheduler.pipelineCronScheduler.scan | PipelineCronScheduler |
| scheduler.pipelineExecutor.drive | PipelineExecutor |
| scheduler.pipelineReconciler.reconcile | PipelineReconciler |
| scheduler.pipelineReconciler.collectLogs | PipelineReconciler |
| background.platformUpgradeExecutor.drive | PlatformUpgradeExecutor |
| background.serviceSessionMirror.reconcile | ServiceSessionMirror |
| background.serviceSessionMirror.runtimeReport | ServiceSessionMirror |

测试入口不在此清单：全局扩展按 `<类全名>#<方法名>` 动态命名，逐个登记不可行，故由 ratchet 冻结「显式 opt-out」一侧，防止新测试继续依赖默认绑定而不留痕迹。

## 降版本护栏（已实现，2026-12-10）

- `PlatformUpgradeExecutor.start(caller, DowngradeConfirmation)`：`target < running` 默认拒绝；`force=true` 还需①平台管理员上下文、②请求回显当前版本字符串（二次确认）、③审计条目 `platform.upgrade.downgrade.forced`、④解包后的迁移清单检查（目标包必须自带 `db/migration/<方言>`，且各方言上限不低于运行构建，否则拒绝——「旧二进制撞新迁移」是独立风险类）。
- 对应测试：`PlatformUpgradeExecutorTest#aForcedDowngradeRefusesAPackageWithNoMigrationInventory`、`#aStaleSchemaCeilingNamesBothVersionsAndRefuses`。
- 残留边界（如实记录）：HTTP 入口的 start 路径中，平台管理员与回显确认检查位于降版本判定之后，测试环境无法改写 `currentVersion()`，故这两段只有代码审查覆盖，无直接单测；建议后续通过可注入的 `InstalledVersion`  seam 补齐。

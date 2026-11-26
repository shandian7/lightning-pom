# Runbook：常驻服务/进程

**适用**：平台管理员 / OWNER / OPERATOR；M14。

常驻服务是 agent 本机的一个裸进程：定义存控制面，agent 内存与磁盘各缓存一份并监督；不是容器编排，也不做跨机调度。容器仍走机器面板的 Docker 页。M15 起可给服务配 TCP/HTTP 健康探针；连续失败越过阈值后，`ON_FAILURE`/`ALWAYS` 会按重启策略重启，`NEVER` 只标记不健康。

## 1. 前置条件

- agent 必须以**非 root** 用户运行；M14-2 起，root agent 不接收服务启动（本片明确不做 runAsUser 降权）。
- agent 广告 `process.run` 才接收服务定义；`process.runAs` 未实现，控制面不会把它当作可用能力。
- 日志目录与工作目录由 agent 本机用户可写；`FileRoots` 是配置边界，不是沙箱。
- 权限：读服务复用 `READ_AGENTS`（OBSERVER 可读）；写/启停/重启/删除/清空日志需要 `MANAGE_SERVICES`（OWNER + OPERATOR）。

## 2. 定义服务

入口：机器面板 → 选中机器 → 「常驻服务」→ 新建服务。

- 运行方式：
  - `JAR`：工作目录 + 主类；agent 用自身 JVM 以 `-cp 工作目录/*:工作目录 主类` 启动，JVM 参数/程序参数按引号感知分词。
  - `FILE`：工作目录 + shell 命令（`sh -c`）。
  - `SCRIPT`：脚本 id 只作溯源；控制面在保存时把脚本正文渲染进 `command`，缓存定义自带正文，agent 离线重启不再回取脚本。
- 工作目录必须是绝对路径；命令/脚本正文上限 64 KiB，拒绝 NUL 与半个代理对。
- 环境变量在创建时以明文提交，落库前进 AES-GCM 信封；**读面只回 `hasEnvironment`，不回值**。已有环境变量的服务暂时禁用界面编辑，避免清空。
- 重启策略：`ON_FAILURE`（默认）/ `ALWAYS` / `NEVER`；`autoStart` 默认关。
- 日志：单段 `logMaxBytes`（默认 10 MiB），保留 `logKeepFiles` 段（默认 5）；agent 另有跨服务全局配额。
- 健康探针（可选）：`NONE`（默认）/ `TCP` / `HTTP`。目标固定 `127.0.0.1`，TCP 只连端口，HTTP 只发一次 GET 且接受 2xx/3xx（不跟重定向、不读体）。间隔 5–300 秒，连续失败 1–10 次判 `UNHEALTHY`，任意成功恢复 `HEALTHY`；不运行任何脚本。探针触发的重启计入崩溃窗口与监督重启预算。

## 3. 启停与重启

- 启动/停止/重启都需要机器有活动会话；机器离线返回 `AGENT_UNREACHABLE`（503），机器拒绝定义返回 `SERVICE_REJECTED`（409）。
- 启动会清零该服务的崩溃窗口与退避；重启是 `FAILED` 服务的恢复入口，也同样清零。
- 停止会取消待重启；进程退出后运行态上报 `STOPPED`。
- 崩溃窗口：agent 滑动 10 分钟记录崩溃时间，5 次进入 `FAILED` 并停止自动重启；`FAILED` 不会自己恢复。
- 运行态：`STARTING/RUNNING/STOPPING/STOPPED/FAILED`；控制面镜像保留最近一次上报，未上报显示「尚未上报」。
- 健康态：`UNKNOWN/HEALTHY/UNHEALTHY`，只在状态变化时进上报；停止、重启、进度中一律回到 `UNKNOWN`，所以“没探测”与“健康”在界面上是两个样子。

## 4. 日志

- 「日志」读该服务最新一段（默认 200 行，最多 2000）；`truncated=true` 表示更早的行**没有**包含在这次回答里，不是“就这些”。
- 「清空日志」要求输入服务名；清空后 agent 关闭并重开日志文件，运行中的进程继续记录。输出内容不进审计链。
- agent 日志全局配额满时逐出最旧归档；这是 agent 侧行为，控制面只看到拉取结果。

## 5. 删除

- 删除要求输入服务名；定义与运行镜像一起删。
- 机器离线时删除在控制面立即生效；agent 下次连接时 reconcile 先补发仍存在的定义，再发 `SERVICE_SNAPSHOT(77)` 点名全集，未点名的缓存服务会被停掉、清日志并写 tombstone。tombstone 之前的版本再到达会被 `TOMBSTONED` 拒绝。
- 删除是破坏性动作，写 `service.delete` 审计。

## 6. 失败与排障

| 现象 | 含义 / 处理 |
|---|---|
| 409 `NAME_TAKEN` | 同一台机器上已有同名服务；不同机器可以同名 |
| 409 `SERVICE_REJECTED` | agent 拒绝定义（字段/run mode/权限/非 root）；读 message 与 agent 日志 |
| 503 `AGENT_UNREACHABLE` | 机器无活动会话；先恢复机器连接，启停/重启不做离线排队 |
| `FAILED` + 10 分钟 5 次 | 崩溃窗口耗尽；修因后手动「重启」清零窗口 |
| `SERVICE_FAILED` 告警 | 规则无参数，扫当前 `FAILED` 稳态；离开 `FAILED` 走 RESOLVED |
| `UNHEALTHY` | 探针连续失败到阈值；看 `probeError`（连接拒绝/超时/HTTP 状态）。`ON_FAILURE`/`ALWAYS` 会触发一次受监督重启，`NEVER` 不会；先查端口与依赖 |
| `SERVICE_UNHEALTHY` 告警 | 规则无参数，扫当前 `UNHEALTHY`；`UNKNOWN` 不触发，离开 `UNHEALTHY` 走 RESOLVED |
| 日志空 | 还没输出、日志被清空或 agent 日志目录不可写；检查 agent 本机目录权限 |
| 控制面离线 | agent 按内存与磁盘缓存继续监督定义；重启后 `autoStart` 服务照常拉起，等下次连接收快照对账。缓存文件含环境变量，目录 0700、文件 0600 |

## 7. 边界

- 探针只在连续失败越过阈值时按重启策略触发一次监督重启；不做依赖 DAG、不做任意脚本/任意主机；跨机调度与容器编排替代仍不做。
- `runAsUser` 不真实降权；agent root 明确拒绝启动。
- 进程 stdout/stderr 不进审计链；动作（创建/修改/删除/启停/重启/清日志）进链。

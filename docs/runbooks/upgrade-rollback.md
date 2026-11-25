# Runbook：升级与回滚

**适用**：平台管理员 + 运维。平台自带升级执行器（升级中心 P2，T333 起闭环完整）：验签、解包、切
`current` 文本指针、重启、健康窗口判定与失败回滚都自动完成。本 runbook 说明它的前提、手工回滚与边界。

## 1. 准备

- 交付包放到 `lightningpom.system.upgrade-dir`（默认 `upgrades`），文件名是裸文件名，不得带路径。
- 同目录放 `<package>.sig`：Ed25519 detached 签名，裸字节或 Base64 均可。
- 远程渠道（Gitee）的 release 附件还要带 `<package>.sha256`：Gitee 的 assets JSON 没有 sha256
  字段，执行器在渠道元数据为空时读这个 sidecar。sidecar 缺失仍可升级（签名是强制项），
  但存在而哈希不符会拒绝。`tools/release-sign.sh` 会同时写 `.sig` 与 `.sha256`。
- 配置 `lightningpom.system.upgrade-public-key`：Base64 的 X.509 Ed25519 公钥；未配置时升级会被拒绝。
- 配好升级前置：`lightningpom.upgrade.backup-command`（默认要求有备份，`require-backup=true`）与重启接线。
  未配 `restart-command` 时执行器回落到交付包自带的 `bin/restart.sh`（Windows `bin/restart.cmd`）；
  两者都没有则升级会在切指针后被判为「未真正重启」并回滚。详见 `application.yml` 的 `lightningpom.upgrade` 段。

## 2. 检查更新（手填预检已废弃）

不再有手填包名/版本的预检。控制台「检查更新」直接读发布通道给出是否有更新；安装时执行器在下载后做 sha256 + Ed25519 验签（见 §3 第 1 步），失败即拒。

## 3. 执行升级

```
POST /api/v1/updates/platform/jobs
```

平台管理员触发；执行器在后台线程走完整流程，控制台进度卡轮询 `GET /api/v1/updates/jobs/{id}`：

1. 下载包与签名 → sha256 + Ed25519 验签；
2. 解包到 `releases/<version>/`（拒绝已存在目录与越界路径）；
3. 执行 `backup-command` 取升级前备份（失败或无备份且不豁免则拒绝，指针不动）；
4. 原子切 `current` 文本指针到新版本，写 `run/upgrade-result.json`；
5. 经 `RestartHook` 拉起：POSIX 走 `bin/restart.sh`（`stop.sh` → `start.sh`），Windows 走 `bin/restart.cmd`
   （WinSW 服务或 `start.bat`）；WinSW 外层通过 `bin/run-current.cmd` 启动时读文本指针定位 jar。
6. **新进程**启动时读 `run/upgrade-result.json`，确认 `current` 仍是本版本，把 job 宣告 `SUCCEEDED`；
   健康窗口（默认 30s）内没有宣告则视为失败。

## 4. 回滚

执行器在切指针之后的任一步失败（重启未请求、新进程未按时宣告）会**自动**回滚：把 `current` 切回
result 文件记录的 `previous` 版本、删除刚解包的 release 目录、再次重启，job 标记 `ROLLED_BACK`。

手工回滚（例如新版本稳定运行数日后才发现问题）：

1. 停平台（`bin/stop.sh` 或 WinSW `stop`）；
2. 把 `current` 文本指针改回旧版本号（一行纯版本号 + 换行；POSIX 也可 `bin/use-release.sh <version>`，
   Windows `use-release.cmd` 会建 junction——但平台执行器的契约是文本指针，手工回滚请保持文本形态）；
3. 若新版本执行过破坏性迁移：用升级前备份恢复数据库（见备份 runbook；恢复后指针须单独改回）；
4. 启动并验证（`bin/start.sh` 或 WinSW `start`，两者都跟随 `current`）。

旧 release 目录在升级成功后保留，直到确认新版本稳定再清理——它是回滚的前提。

## 5. 边界

- 平台不接收任意 URL、不接收运行时上传的可执行文件；包来源与公钥都是部署配置。
- `RestartHook` 返回 `true` 只表示「重启命令已成功请求」；真正的成功由新进程的 result 宣告，二者分离，
  避免「进程没起来却报升级成功」。
- `current` 是文本版本指针：POSIX `start.sh`/`stop.sh`、Windows `start.bat` 与 WinSW 的 `run-current.cmd`
  都在启动时读它。agent/runner 的自升级另走 detached helper，用 junction/symlink 形态，互不混用。
- cluster 形态可用镜像滚动替代目录切换，但预检/记录/结果宣告仍走本执行器。

## 6. Agent 会话与 cluster 迁移（V114–V116）

- V114 把 agent 名称/公钥唯一性改为仅对活跃行生效，并规范化历史公钥。升级前必须停旧实例、备份数据库；存在活跃大小写重复 key 时迁移会失败，需人工确认身份后再继续。
- V115 增加会话路由与 revocation epoch，V116 增加加密任务队列。所有 cluster 节点必须共享同一 MySQL 和 `CredentialKeyring`；keyring 不一致时任务解密失败并拒绝执行。
- 部署顺序：停旧节点 → 备份 → 执行 V114–V116 → 启动全部新节点 → 确认 `agent_session_task` 可读写 → 恢复 Agent 连接。不要与旧二进制混跑。
- 回滚：若已用同 name/key 重新纳管，恢复 V114 前的唯一索引可能失败，必须使用升级前备份；V115/V116 的表可保留，但回退二进制前先排空 `PENDING/LEASED` 任务。
- `lightningpom.agent.cluster.instance-id` 建议设置为部署内稳定且唯一的值；留空时使用进程级 UUID，重启后旧路由会等待租约过期。

## 7. 发布前后回验

签名后、上传前，对同一个目录跑一次离线检查：

```
tools/release-sign.sh <private-key> lightningpom-*.tar.gz
tools/release-verify.sh --key upgrade-trust.pem --require-sha256 <dir>
```

发布后，再用 Gitee 的同一套 URL 形状把附件下载回来验一遍：

```
GITEE_TOKEN=... tools/release-verify.sh --key upgrade-trust.pem --remote owner/repo@v0.0.3 --require-sha256
```

检查项：三个 tar.gz 各一份（拒绝 `-recheck`）、版本一致、`.sig` 用公钥验通、`.sha256` 与字节
一致、归档根只有 `bin/current/releases`、release 内的 `start.sh`/`stop.sh` 可执行且通过
`sh -n`。这条回验覆盖的是「发出去的东西」，不是「构建机上的东西」。

需要字节复现证据时（两个独立目录各做一次 clean 构建），再跑：

```
tools/dist-reproducibility.sh
```

它比 push 门禁贵一个数量级，所以放在发布前/定时，而不是每次提交。

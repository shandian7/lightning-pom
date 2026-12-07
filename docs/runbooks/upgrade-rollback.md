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

### 分批发放与自动熔断（机器升级）

机器升级和平台升级不是同一条路：机器侧由**预检**决定要不要下发，三个开关都在控制面的 `application.yml`：

| 键 | 默认 | 作用 |
| --- | --- | --- |
| `LIGHTNINGPOM_UPGRADE_AGENT_COHORT_LABEL` | 空 | `key` 或 `key=value`。空 = 全量放开；设了之后，没带这个标签的机器被**显式拦下**，理由是"这一波还没轮到它"，不是一次失败 |
| `LIGHTNINGPOM_UPGRADE_AGENT_MAX_FAILURE_RATE` | `0.5` | 同一目标版本的近期终态尝试里，失败占比达到这个比例就暂停新的尝试 |
| `LIGHTNINGPOM_UPGRADE_AGENT_MIN_SAMPLE` | `5` | 触发熔断所需的最少尝试条数——一次失败不等于一个失败率 |

用法：先给金丝雀机器打标签（例如 `rollout=canary`），配好 cohort 只放开这一批；观察完再换成下一批标签，或者直接清空放开全量。熔断是兜底而不是替代：某个版本在多台机器上连续失败时，它会停下后续尝试并把原因写出来，不会一路静默推下去。

另外，机器自己也会拒绝比它当前版本更旧的包；真要回退，需要在**那台机器上**加 `--allow-downgrade`，控制面无法代劳。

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
- V115 增加会话路由与 revocation epoch，V116 增加加密任务队列。所有 cluster 节点必须共享同一 MySQL 或 PostgreSQL 和 `CredentialKeyring`；keyring 不一致时任务解密失败并拒绝执行。
- 部署顺序：停旧节点 → 备份 → 执行 V114–V116 → 启动全部新节点 → 确认 `agent_session_task` 可读写 → 恢复 Agent 连接。不要与旧二进制混跑。
- 回滚：若已用同 name/key 重新纳管，恢复 V114 前的唯一索引可能失败，必须使用升级前备份；V115/V116 的表可保留，但回退二进制前先排空 `PENDING/LEASED` 任务。
- `lightningpom.agent.cluster.instance-id` 建议设置为部署内稳定且唯一的值；留空时使用进程级 UUID，重启后旧路由会等待租约过期。

## 7. 发布前后回验

一条命令完成「构建 → SBOM → 来源证明 → 签名 → 回验」，顺序固定，不能拆开手动跑：

```
tools/release-batch.sh <private-key>                 # 默认输出到 target/release-<version>/
tools/release-batch.sh <private-key> --out dist      # dist/ 已被 .gitignore 忽略，适合流水线
```

它依次做五件事：

1. `-DskipTests -Pstandalone package` 生成三个 tar.gz。门禁已在本提交上跑过，发布构建不重复跑测试，
   否则发出去的二进制与门禁测过的不是同一次构建。
2. `tools/sbom.sh` 生成 CycloneDX 1.6 聚合 SBOM（当前 119 个组件、105 个带哈希），并校验 `specVersion`、
   每个组件的 purl、三个交付件是否都在——只写文件不校验，等于把「有文件」当成「可用」。
3. `tools/release-attest.sh` 写 `attestation.json`：提交 SHA（40 位十六进制）、分支、工作树是否干净、
   每个包的 sha256 与字节数、SBOM 的 sha256、构建 JDK/Maven/主机/时间。脏树默认拒绝，本地演练用
   `--allow-dirty`，此时文档里记 `tree: dirty` 而不是假装干净。
4. `tools/release-sign.sh` 给三个包和 `attestation.json` 各写 `.sig` 与 `.sha256`。私钥只被这一个程序
   使用，attestation 的签名也交给它，不另写一份签名逻辑。
5. `tools/release-verify.sh --require-sha256 --require-attestation` 回验该目录，通过后才谈上传。

上传的就是第 5 步验过的目录。GitHub 侧 `.github/workflows/release.yml` 在 `v*` 标签上执行同一条命令
（私钥来自 `RELEASE_SIGNING_KEY` 机密，用完即弃），再把 `dist/*` 作为附件发布。**Gitee Go 目前没有发布
阶段**，Gitee 渠道仍要人工执行这条命令——这是已知缺口，不是自动化已覆盖。

手动分步（只用于排障，正常发布不要拆）：

```
tools/sbom.sh <dir>
tools/release-sign.sh <private-key> <dir>/lightningpom-*.tar.gz
tools/release-verify.sh --key upgrade-trust.pem --require-sha256 --require-attestation <dir>
```

发布后，再用 Gitee 的同一套 URL 形状把附件下载回来验一遍：

```
GITEE_TOKEN=... tools/release-verify.sh --key upgrade-trust.pem --remote owner/repo@v0.0.3 \
  --require-sha256 --require-attestation
```

检查项：三个 tar.gz 各一份（拒绝 `-recheck`）、版本一致、`.sig` 用公钥验通、`.sha256` 与字节
一致、归档根只有 `bin/current/releases`、release 内的 `start.sh`/`stop.sh` 可执行且通过
`sh -n`；加 `--require-attestation` 时再看：`attestation.json.sig` 用同一把公钥验通、`source.commit`
是完整 SHA、每个包的哈希与字节数与目录一致、SBOM 哈希一致，且目录里每个 tar.gz 都必须被文档覆盖（反向
也要成立：文档列了却不存在的文件同样失败）。这条回验覆盖的是「发出去的东西」，不是「构建机上的东西」。

需要字节复现证据时（两个独立目录各做一次 clean 构建），再跑：

```
tools/dist-reproducibility.sh
```

它比 push 门禁贵一个数量级，所以放在发布前/定时，而不是每次提交。

## 8. 签名密钥轮换与吊销

平台没有 CRL，也没有在线吊销查询：信任锚是每个部署的配置项
`lightningpom.system.upgrade-public-key`，所以「吊销」只能通过换锚实现。轮换顺序不能反，否则会出现
「新包没人信、旧包还能装」的窗口。

1. 在离线机器上生成新密钥对：`tools/release-keygen.sh <新目录>`。它会拒绝覆盖已存在的私钥；旧的
   `ed25519.key` 改名留存（例如 `ed25519-<日期>.key`），不要删除——旧包的验签记录要能追溯。
2. 演练：用新私钥对一个已发布版本重新签一份副本，用新的 `upgrade-trust.pem` 跑
   `tools/release-verify.sh --key <新 pem> --require-sha256 --require-attestation <副本目录>`，确认
   验签链路可用，再进入下一步。
3. 先换锚、后发版：把新公钥写入所有部署的 `upgrade-public-key`，滚动重启。这一步之后，旧钥匙签的包
   会被拒绝——包括已经下载但还没安装的包，所以要在维护窗口内做。
4. 用新钥匙发一次版本：`tools/release-batch.sh <新私钥> --out dist`。attestation 里的签名与包签名
   都来自新钥匙，客户端的 `UpgradePackage.verify` 会同时校验 sha256 与 Ed25519。
5. 记录：发布说明里写清轮换日期与新公钥指纹（`openssl pkey -pubin -in upgrade-trust.pem -outform DER
   | openssl dgst -sha256`），这是部署侧核对锚是否换对的唯一凭据。

私钥丢失按泄露处理：立即执行上面的 1–3，不要试图用旧锚继续发布。私钥泄露时，第 3 步之前签出的包在
仍信任旧锚的部署上依旧可安装——这是本地信任锚模型的已知边界，只能靠尽快换锚缩短窗口。

# Runbook：生产部署

**适用**：运维部署 LightningPom 控制面、runner（构建机）与 agent（被管主机）。**不适用**：本地开发（用
`compose.yaml` 或直接 `mvn spring-boot:run` 即可，见 README）。

本文只给「怎么把已经构建好的交付件放到生产」。包的生成与验签见[升级与回滚](upgrade-rollback.md) §7；
备份恢复见[备份与恢复](backup-restore.md)。

## 1. 组件与形态

| 进程 | 监听端口 | 出站连接 | 进程模型 |
| --- | --- | --- | --- |
| access-gateway | 18081 | 其余七个服务的 `/internal/**`；可选 OIDC / SMTP / Webhook / S3 / AI provider / Nacos（仅配置导入） | 每服务一进程，多实例共享 MySQL 或 PostgreSQL |
| identity-access | 18082 | — | 同上 |
| asset-operations | 18083 | access-gateway 的会话内网端点 | 同上 |
| pipeline-build | 18084 | access-gateway / system-config 的内网端点 | 同上 |
| aigc | 18085 | access-gateway / observability / pipeline-build / system-config 的内网端点 | 同上 |
| observability | 18086 | — | 同上 |
| system-config | 18087 | — | 同上 |
| audit-service | 18088 | — | 同上 |
| runner `next-runner` | **无** | `wss://<网关>/api/v1/agent/session` | 单进程，**同时只跑一个构建** |
| agent `next-agent` | 视配置 | 同上 | 单进程 |

要点：runner/agent 没有自己的 HTTP 面，全部动作都由网关发起、它们持有一条出站 WebSocket。控制台流量**只从
18081 进**，网关按路由表把 `/api/**` 转发给对应服务；服务之间只走 `/internal/**`，由一个所有进程共享的
`LIGHTNINGPOM_INTERNAL_TOKEN` 守门（见 §1.1）。因此防火墙对外只放行 18081，内网只需放行各服务到对端的端口。

### 1.1 端口、路由与内部调用

| 服务 | 端口 | 环境变量前缀 |
| --- | --- | --- |
| access-gateway | 18081 | `LIGHTNINGPOM_REMOTE_*`（作为客户端指向各服务） |
| identity-access | 18082 | `LIGHTNINGPOM_REMOTE_IDENTITY_ACCESS_URL` 等 |
| asset-operations | 18083 | 同上 |
| pipeline-build | 18084 | 同上 |
| aigc | 18085 | 同上 |
| observability | 18086 | 同上 |
| system-config | 18087 | 同上 |
| audit-service | 18088 | 同上 |

- 每个服务的 HTTP 端口由 `server.port`（默认即上表）决定；容器形态用 `SERVER_PORT` 覆盖。
- 网关的路由表把 `/api/v1/ops/**` 留在本地，其余 `/api/**` 按前缀转发：身份与租户（含 users/tenants/session）、
  资产与终端与命令与文件、流水线与构建、AI/知识库/MCP、告警与指标、系统设置与升级、审计读侧。
- 服务间调用一律走 `/internal/**`，并带 `X-LightningPOM-Service-Token`。每次出站调用由
  `InternalServiceAuth` 签发一个 HMAC-SHA256 短期令牌（`v1.<payload>.<sig>`），绑定调用方 `iss`、目标方 `aud`、
  精确的 `METHOD /path` `scope` 与 2 分钟有效期（最长接受 5 分钟）；服务端经 `InternalServiceTokenFilter`
  校验签名、目标、作用域与时效（允许 30 秒时钟偏差）。所有控制面进程必须配置 `LIGHTNINGPOM_INTERNAL_TOKEN`
  作为部署签名密钥；留空表示不校验，只适用于可信单盒（`standalone`）。启用 `cluster` profile 时，声明了该属性却留空
  会导致服务**启动失败**（`ClusterInternalTokenGuard`），避免把内网路由暴露出去。详见 ADR 0014。
- **旧令牌迁移与强制执行**：默认同时接受签名令牌和旧静态令牌，因此滚动升级无需同时重启；所有对端升级完成后设置
  `LIGHTNINGPOM_INTERNAL_SIGNED_ONLY=true`（`compose-cluster.yaml` 默认 true）即可拒绝旧静态令牌，旧客户端会收到
  401 并在内部门指标与日志中留下 `signed_required` 原因。
- **每服务独立凭据（可选）**：配置 `LIGHTNINGPOM_INTERNAL_PEER_TOKENS=identity-access=<key>,access-gateway=<key>,...`
  后，服务端按令牌 `iss` 选用对端独立密钥校验（每个服务自己的 `LIGHTNINGPOM_INTERNAL_TOKEN` 就是它的出站凭据），
  未登记的 `iss` 直接拒绝；不配置时沿用共享部署密钥。
- **内部路由限流与审计**：每个已认证调用方默认每分钟 12000 次上限
  （`LIGHTNINGPOM_INTERNAL_RATE_LIMIT_PER_MINUTE`，0 关闭），超限返回 429 与契约错误码 `RATE_LIMITED`，并计入
  `lightningpom.internal.rate_limited`；通过的调用在请求属性 `lightningpom.internal.caller` 记录认证调用方，
  拒绝日志只记录稳定原因与请求行，绝不记录令牌或密钥。出站内部 `RestClient` 还带连接/读取超时
  （`LIGHTNINGPOM_INTERNAL_CONNECT_TIMEOUT_MILLIS` 默认 5000、`LIGHTNINGPOM_INTERNAL_REQUEST_TIMEOUT_MILLIS`
  默认 300000）。
- **不停机轮换**：① 为所有服务同时设置 `LIGHTNINGPOM_INTERNAL_TOKEN=<新值>` 与
  `LIGHTNINGPOM_INTERNAL_TOKEN_PREVIOUS=<旧值>` 并滚动重启，此时服务端同时接受新旧两个签名密钥，客户端只发送新值；
  ② 全部实例就绪后清空 `LIGHTNINGPOM_INTERNAL_TOKEN_PREVIOUS` 并再次滚动重启。轮换期间新旧密钥仅存在于
  进程环境与内网请求头，不写入会话、数据库或审计事件。
- 客户端地址属性形如 `LIGHTNINGPOM_REMOTE_<服务名>_URL`（如 `LIGHTNINGPOM_REMOTE_SYSTEM_CONFIG_URL`）。
  各服务的兜底默认值是上表的本机端口（`http://127.0.0.1:<端口>`），因此在一台机器上直接启动全部服务
  无需额外配置；容器、systemd 与多机部署按实际地址填写，`compose.yaml` 已把 Compose 服务名注入这些变量。

## 2. 形态 A：systemd（推荐，随包提供）

交付包已自带单元模板，**不要手写第二份**：

```
next-dist/src/main/distribution/bin/access-gateway/lightningpom-access-gateway.service
next-dist/src/main/distribution/bin/agent/lightningpom-agent.service
next-dist/src/main/distribution/bin/runner/lightningpom-runner.service
```

八个服务各自一份单元（模板已是 drop-in，替换占位符即可）；以网关为例：

```ini
# /etc/systemd/system/lightningpom-access-gateway.service
[Service]
Type=forking
PIDFile=/opt/lightningpom/run/access-gateway.pid
Environment="JAVA_HOME=/usr/lib/jvm/java-25"
WorkingDirectory=/opt/lightningpom
ExecStart=/opt/lightningpom/bin/start.sh
ExecStop=/opt/lightningpom/bin/stop.sh
Restart=on-failure
RestartSec=10
```

runner（单元里有两个 `REPLACE_ME`，**必须替换**）：

```ini
# /etc/systemd/system/lightningpom-runner.service
[Service]
Type=forking
PIDFile=/opt/lightningpom-runner/run/runner.pid
Environment="LIGHTNINGPOM_SERVER=wss://console.example.com/api/v1/agent/session"
Environment="LIGHTNINGPOM_RUNNER_NAME=build-01"
ExecStart=/opt/lightningpom-runner/bin/start.sh --server=${LIGHTNINGPOM_SERVER} --name=${LIGHTNINGPOM_RUNNER_NAME}
ExecStop=/opt/lightningpom-runner/bin/stop.sh
Restart=on-failure
RestartSec=10
```

- `LIGHTNINGPOM_SERVER` 必须是**完整会话 URL**（带 scheme 和 `/api/v1/agent/session` 路径）；只给 host:port
  会在注册后永远等不到会话，错误只在 `logs/runner.log` 里以 WARNING 出现。
- 明文 `ws://` 仅允许回环地址；跨主机一律 `wss://`。
- 安装步骤按单元头部注释：替换占位符 → 拷到 `/etc/systemd/system/` → `daemon-reload` → `enable --now`。

### 2.1 JVM 参数与冷启动加速

八个控制面服务的 `bin/start.sh` 已带默认 JVM 参数，不需要在单元里重复：

- `-XX:MaxRAMPercentage=75.0`：按 cgroup 限额（容器）或物理内存（裸机）取 75% 作为堆上限；
- `-XX:+ExitOnOutOfMemoryError`：OOM 直接退出，交给 systemd `Restart=on-failure` 拉起，而不是留一个半死进程；
- `-XX:+AutoCreateSharedArchive -XX:SharedArchiveFile=$APP_HOME/run/<service>.jsa`：按 JAR 生成并复用
  AppCDS 类数据归档。

两个开关覆盖默认行为：

| 变量 | 作用 |
| --- | --- |
| `LIGHTNINGPOM_JVM_OPTS` | **整体替换**上面的参数串（想保留 CDS 就自己带上 `-XX:+AutoCreateSharedArchive …`） |
| `LIGHTNINGPOM_CDS=off` | 只关掉归档，保留内存与 OOM 参数；适用于 `run/` 只读、NFS/tmpfs 或审计要求不得写额外文件的环境 |

实测（Java 25.0.5、SQLite、identity-access、以 `/actuator/health` 返回 `UP` 计时，同机交替各跑两次）：
无归档 `2.00s / 2.00s`，有归档 `1.71s / 1.71s`，约快 15%；首次运行（写归档）`1.99s`，没有额外慢启动。
代价是每个服务约 62 MB 归档，八个服务合计约 0.5 GB，且**每次换 JAR 后自动重建**（旧归档不会被复用，
无需手工清理）。若 `run/` 挂在 tmpfs 上，归档每次重启都会重建——这类部署建议 `LIGHTNINGPOM_CDS=off`。
`run/` 只读时启动仍然成功（实测退出码 0、健康检查 `UP`），只是不写归档。

### 2.2 agent：执行边界与宿主加固

agent 的单元模板是 `next-dist/src/main/distribution/bin/agent/lightningpom-agent.service`，头部注释是安装步骤。
可选开关以注释形式列在单元里，取消注释即生效，名字与 `AgentSettings` 读的完全一致。

**第一次部署先把执行根写进单元**（例如 `Environment="LIGHTNINGPOM_AGENT_EXEC_ROOTS=build=/srv/build"`），再启动服务：
默认模式是 `enforce`，没有根就没有放行，这是刻意的——一个还没说清"工作可以在哪跑"的机器，答案只能是拒绝启动。

| 变量 | 作用 | 默认 |
| --- | --- | --- |
| `LIGHTNINGPOM_AGENT_EXEC_ROOTS` | 命令允许运行的本机目录，形如 `build=/srv/build,release=/srv/release`：id 上线，路径留本机 | 空 |
| `LIGHTNINGPOM_AGENT_EXEC_POLICY` | `shadow` 只判定并记录、照旧执行；`enforce` 判定即拒绝 | `enforce` |
| `LIGHTNINGPOM_AGENT_EXEC_POLICY_SHADOW_UNTIL` | shadow 的日落日期，过期后 agent 拒绝以 shadow 启动 | 空 |
| `LIGHTNINGPOM_AGENT_ALLOW_DOWNGRADE` | 允许安装比当前版本更旧的升级包 | `false` |

三条硬规则：

1. 默认就是 `enforce`，而 `enforce` 没有执行根时 agent **启动即拒绝**——所以安装时的顺序是：先配执行根，再启服务。
2. 想先看"哪些会被拒"再开拒，用 `shadow`；它必须带日落日期，过期后同样拒绝启动。影子模式是过渡态，不是长期状态。
3. 执行根的属主必须是 agent 用户或 root，且组与其他不可写；共享构建目录只能在该根上显式标记
   `allowShared`，并且会进审计。

宿主加固写在单元的 `[Service]` 段，随包生效：

| 项 | 值 | 作用 |
| --- | --- | --- |
| `UMask` | `0077` | 命令写出的文件默认只有属主可读 |
| `KillMode` | `control-group` | 停服务时连同命令派生出的整个进程组一起结束 |
| `TimeoutStopSec` | `20` | 到点未退出直接 SIGKILL |
| `LimitCORE` | `0` | 核心转储可能含密钥，关闭 |
| `PrivateTmp` | `yes` | 每个服务一份私有 `/tmp` |
| `RestrictSUIDSGID` | `yes` | 禁止创建 setuid/setgid 文件 |
| `LockPersonality` | `yes` | 锁定执行域 |
| `CapabilityBoundingSet` | 空 | 丢弃全部 capability |

两项**故意没有写进单元**：

- `NoNewPrivileges=yes` 与默认的 `sudo systemctl restart` 互斥：sudo 是 setuid 二进制，而 NNP 正是要挡这个。
  换成不经过 setuid 的重启路径即可，步骤见下。
- `ProtectSystem=strict` / `ProtectHome=read-only` 同时会限制执行根能落在哪。等这台机器的执行根定下来再按需打开，
  并把 agent 自己的数据与 run 目录加进 `ReadWritePaths=`。

#### 在 NoNewPrivileges 下重启（polkit 路径）

包内的 `bin/` 带了两份数据文件和一份开关配合使用：

```bash
APP_HOME=/opt/lightningpom

# 1. polkit 规则：只放行 agent 账号对这一个单元的 stop/start/restart，别的照旧走 polkit 默认
sed "s/REPLACE_ME_WITH_THE_AGENT_USER/lightningpom/" \
  "$APP_HOME/bin/50-lightningpom-agent.rules" > /etc/polkit-1/rules.d/50-lightningpom-agent.rules
chmod 0644 /etc/polkit-1/rules.d/50-lightningpom-agent.rules

# 2. drop-in：打开 NoNewPrivileges
install -d /etc/systemd/system/lightningpom-agent.service.d
install -m 0644 "$APP_HOME/bin/no-new-privileges.conf" \
  /etc/systemd/system/lightningpom-agent.service.d/

# 3. 让升级助手走不经过 sudo 的重启路径
#    Environment="LIGHTNINGPOM_AGENT_SERVICE_MANAGER=systemd-polkit"
systemctl daemon-reload && systemctl restart lightningpom-agent
```

这个模式下 `--serviceManagerPrefix` 会被忽略。如果还留着 `sudo`，助手会调 `sudo systemctl`，NNP 让它失败，
升级以 `LOCAL_FAILED stop-failed` 结束并回滚——不会静默留在旧版本。

## 3. 形态 B：容器（Compose）

仓库根目录 `compose.yaml` + `Dockerfile` 提供**单盒八服务**（外加可选的 runner / agent）形态，数据全在命名卷 `lightningpom-data`（挂 `/data`）。同一个镜像用 `LIGHTNINGPOM_SERVICE` 选择要启动的服务：八个控制面服务按 Spring Boot `layers.idx` 分层解包到 `/app/<服务>/`（依赖层先于应用层复制，改业务代码时复用依赖层缓存），runner/agent 仍为 `/app/<服务>.jar`。

```bash
cp .env.example .env          # 改掉默认口令
docker compose up -d --build
docker compose ps             # healthcheck 走该服务自己的 /actuator/health
```

`Dockerfile` 运行期把可写路径固定为 `/data/{logs,backups,spool}`，`/app` 只读。若用 bind mount 而非命名卷，
把宿主机目录 `chown 10001:10001`（镜像内固定 uid/gid）。

本机试用 PostgreSQL 时可带 `pg` profile 起一个带 pgvector 的库，再把控制面指过去：

```bash
docker compose --profile pg up -d postgres
# 控制面环境里设置：
#   LIGHTNINGPOM_DB=jdbc:postgresql://127.0.0.1:5432/lightningpom
#   LIGHTNINGPOM_DB_DRIVER=org.postgresql.Driver
```

该 profile 默认不启动，普通 `docker compose up` 仍是 standalone/SQLite。集群形态可以用镜像滚动替代目录切换，
但升级执行器的契约不变（见[升级与回滚](upgrade-rollback.md) §6）。

### 3.1 本地/评测一键编排（standalone-up.sh）

本地评测或开发不需要逐进程开八个终端，仓库提供 `tools/standalone-up.sh`（决策见
[ADR 0013](../adr/0013-standalone-orchestration-and-footprint.md)）：

```bash
bash tools/standalone-up.sh up      # 缺 jar 时先打包；identity → gateway → 其余六个，逐个等就绪
bash tools/standalone-up.sh status
bash tools/standalone-up.sh logs [service]
bash tools/standalone-up.sh down    # 逆序 SIGTERM，最多等 35s 后 SIGKILL
```

- 共享 SQLite 库、内部 token、asset key、备份、spool、pid 与每服务日志都在 `work/standalone/`
  （`STANDALONE_HOME` 可覆盖，目录已被 git 忽略）。
- 默认引导账号 `admin` / `admin1234567` 且首次登录强制改密（与 `compose.yaml` 一致）；可用
  `LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN`、`LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD`
  覆盖，密码须至少 12 位。
- 只用于本地评测/开发，不是生产守护进程；生产用 §2 的 systemd 单元或 §3 的集群编排。最低资源规格见
  [容量规划](capacity-planning.md) §1.1。

## 4. 形态 C：反向代理与 TLS

TLS 在代理终止，容器/进程仍在明文 18081。**三个必须成对设置的开关**（漏一个都会以不同方式坏掉）：

| 开关 | 值 | 为什么 |
| --- | --- | --- |
| `LIGHTNINGPOM_FORWARD_HEADERS` | `FRAMEWORK` | 让进程知道自己在 HTTPS 后面；默认 `none`，直连公网时**绝不能**开 |
| `LIGHTNINGPOM_COOKIE_SECURE` | `true` | 会话 cookie 加 Secure；明文链路上浏览器根本不会回传它（表现为登录后立刻掉线） |
| OIDC（可选） | `LIGHTNINGPOM_OIDC_REDIRECT_URI=https://…/api/v1/oidc/callback` | 回调是配置出来的，不是从请求推断——反代后推断出的会是内部地址 |

nginx 片段（WebSocket 需要显式升级头，且超时给足）：

```nginx
server {
    listen 443 ssl;
    server_name console.example.com;

    location / {
        proxy_pass http://127.0.0.1:18081;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        # agent/runner 会话是长连接，读超时按“心跳间隔的若干倍”给
        proxy_read_timeout 300s;
        proxy_send_timeout 300s;
    }

    location /api/v1/agent/session {
        proxy_pass http://127.0.0.1:18081;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_read_timeout 3600s;   # 会话靠心跳维持，超时必须大于心跳间隔
    }
}
```

Caddy 等价写法更短（`reverse_proxy` 默认处理 Upgrade）：

```caddyfile
console.example.com {
    reverse_proxy 127.0.0.1:18081 {
        transport http {
            read_timeout 3600s
        }
    }
}
```

## 5. 数据与密钥布局

| 路径 | 内容 | 备份责任 |
| --- | --- | --- |
| `lightningpom.db`（+ `-wal`/`-shm`） | 全部状态 | **必须**，用平台备份接口而非直接拷贝文件 |
| `backups/` | 加密备份 `.lightningpombak` | 平台生成 |
| `logs/` | 滚动日志 | 无需备份 |
| `spool/` | 传输暂存（默认 JVM temp） | 无需 |
| `run/` | pid、`upgrade-result.json` | 无需 |
| `releases/` + `current` | 版本目录与文本指针 | 无需（回滚依赖它，别清） |

cluster 形态没有本地 `lightningpom.db`：状态在 MySQL 或 PostgreSQL 里，备份走
[MySQL / PostgreSQL 备份](mysql-backup.md)；`releases/`、`current` 与 `run/` 的恢复责任不变。

密钥类环境变量（32 字节 Base64，`openssl rand -base64 32`）：`LIGHTNINGPOM_ASSET_CREDENTIAL_KEY`
（standalone 可留空，首启在库旁生成）、`LIGHTNINGPOM_MFA_KEY`、`LIGHTNINGPOM_SYSTEM_BACKUP_KEY`、
`LIGHTNINGPOM_SYSTEM_CERTIFICATE_KEY`。cluster 形态**必须**显式设置 asset key（各实例要能解开同一批行）。

## 6. 首次启动

1. 确认 1–5 的配置就绪，尤其是库可写、`current`/jar 就位；
2. 启动并等待 `/actuator/health` 返回 200（匿名）；
3. 用 bootstrap 账号登录：`LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN`（默认 `admin`）+
   `LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD`。仅在用户表为空时创建，密码太短会被拒（≥12 字符）；
4. 若交付使用发布默认口令，首登会被强制改密（`…_REQUIRE_PASSWORD_CHANGE=true`）；
5. 建租户/纳管 runner：把 §2 的 `--code=<注册码>` 交给 `bin/start.sh`（或在控制台注册后把它交给 runner）。

## 7. 验收

```
curl -fsS https://console.example.com/actuator/health          # 匿名，进程存活即可用
curl -fsS https://console.example.com/actuator/prometheus \
     -H "Authorization: Bearer $LIGHTNINGPOM_METRICS_TOKEN"    # token 未配置时该门不存在，仍需登录
```

- 控制面：`/actuator/health` 匿名；`/actuator/metrics` 与 `/actuator/prometheus` 面向已登录的操作员；
  配置 `lightningpom.metrics.token` 后，Prometheus 还接受 bearer。其余 actuator 端点不暴露。
- runner：控制台里应出现该 runner 且 `build.svn` / `build.docker` 能力与其机器相符；缺失能力会如实显示为
  不可用，而不是假装在线。
- 端到端：触发一次最小构建，确认构建记录成功、制品可被发布阶段拉取。

## 8. 边界

- 平台不做热恢复：恢复接口只解到 staging，必须停机替换库文件（见[备份与恢复](backup-restore.md)）。
- 备份没有定时/保留/对象存储之外的下载上传 UI；S3 镜像是可选增强。
- SQLite 形态只有一条 Hikari 连接（审计链要求单写者），**不要**把它当多写集群用；要多实例请切 cluster
  （MySQL 或 PostgreSQL）。
- cluster 的数据库由 `LIGHTNINGPOM_DB` 选择：`jdbc:mysql://…` 或 `jdbc:postgresql://…`；后者还要把
  `LIGHTNINGPOM_DB_DRIVER` 设为 `org.postgresql.Driver`，并安装 pgvector 扩展（知识库检索用）。
- runner 的 `attemptTimeout` 默认 15s，超时构建以 `TIMED_OUT` 结束并可按 stage 的 retry 策略重试。

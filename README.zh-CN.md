# LightningPom

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![JDK](https://img.shields.io/badge/JDK-25+-orange.svg)](https://java.com)
[![Node](https://img.shields.io/badge/Node-22-green.svg)](https://nodejs.org)

LightningPom 是一个自托管运维平台：控制面（Java 25 + Spring Boot）与每台被管机器上的
agent 通过一条 WebSocket 会话协作，构建跑在独立的 runner 上，控制台是同源部署的
React + Ant Design 前端。

> **仅在你拥有或获授权的机器上使用。** LightningPom 能在已纳管的节点上执行命令、传输
> 文件和管理服务，请只在有权操作的范围内部署。

## 能力

- **控制面** — HTTP API、WebSocket 会话端点、安全链、调度、审计与告警。授权在用例层
  默认拒绝，按角色与租户收口；每个租户一条 append-only 哈希链审计。
- **agent** — 被管机器上的守护进程。一条 WebSocket 会话承载命令执行、文件浏览/写入、
  Docker 操作与常驻服务监督，自身由 systemd 或 Windows 服务守护。
- **runner** — 独立构建执行面，有自己的身份，复用 agent 会话协议做 Git/SVN 拉码与容器构建。
- **控制台** — React + Ant Design，同源部署，构建产物随可执行 jar 出厂。
- **账号与访问** — MFA、OIDC、邀请制、角色与租户范围。
- **AI、MCP 与知识库** — 平台 AI provider 目录与租户凭据/选用、OpenAI 兼容的流式
  聊天与 embeddings、出站模型白名单；MCP 服务端提供只读/受控写/破坏性工具与客户端
  注册撤销；pgvector 支撑的向量、全文与混合检索知识库。
- **运维** — 脚本与命令模板、在线文件管理、Docker/Swarm、在线构建、agent 签名自升级、
  分发发布与回滚、告警、监控与历史、备份、证书与升级预检。

## 架构

<p align="center">
  <a href="docs/architecture.html">
    <img src="docs/architecture-overview.svg" alt="LightningPom 高层架构图" width="960">
  </a>
</p>

[打开详细交互式架构图](docs/architecture.html)，可复制图片或导出 SVG / PNG / PDF。
CDN 图片导出不可用时，仍可离线导出静态 SVG。

## 仓库结构

| 模块 | 职责 |
|---|---|
| `next-common` | 线协议契约、共享值类型与多模块共用领域服务/用例编排（零 I/O、无框架依赖） |
| `next-runtime-io` | 仅依赖 JDK 的共享文件 I/O 工具（断点传输、内容摘要、已安装版本读取） |
| `next-platform-starter` | 共享运行时内核：JDBC 适配器、迁移脚本、Flyway、可观测辅助、internal 调用鉴权辅助 |
| `next-service-clients` | 跨服务调用共享 HTTP 客户端适配器（不依赖任何服务模块） |
| `next-access-gateway` | 接入网关：机器侧 API、agent 会话、执行面、控制台外壳 |
| `next-identity-access` | 身份与访问：租户、成员、账号、会话、登录 |
| `next-asset-operations` | 资产运维：Docker 与 Swarm、命令、文件、传输台账 |
| `next-pipeline-build` | 流水线构建：定义、实例、阶段、模板 |
| `next-aigc` | AI 知识库：数据集、分块、检索 |
| `next-observability` | 可观测：告警、规则、指标、投递 |
| `next-system-config` | 系统配置：租户变量、升级任务、发布通道 |
| `next-audit-service` | 审计服务：审计链的读侧 |
| `next-runner` | 构建执行 daemon |
| `next-agent` | 节点 agent |
| `next-contract-tests` | wire 契约测试 |
| `next-archtests` | 架构/文档/清点守门 |
| `next-dist` | 交付打包（各服务/agent/runner 的 tar.gz） |
| `next-cloud-alibaba` | 仅 cluster profile 编译：Nacos 配置中心 |
| `ui` | 控制台前端 |

## 环境要求

- **JDK 25**：根 `pom.xml` 的 enforcer 把 JDK 钉在 `[25,26)`，编译器用 `release=25`。
- **Maven 3.9+**：用仓库自带 wrapper（`./mvnw`，Maven 3.9.16）。wrapper 不选 JDK，
  `JAVA_HOME` 仍需指向 JDK 25。
- **Node 22 LTS** 与 **pnpm 12.21.0**：控制台构建（`ui/package.json` 的 `engines.node` 为
  `>=20.19`；CI 钉 Node 22 与 pnpm 12.21.0；本机 Node 26.15.0 亦已验证）。

## 快速开始（standalone，本地）

standalone 用 SQLite，无中间件。控制面拆为 8 个 Spring Boot 服务，每个服务独立进程、独立端口，
另有 agent 与构建 runner。所有服务共用同一个 SQLite 数据库（仓库根 `lightningpom.db`，可用
`LIGHTNINGPOM_DB` 覆盖）、同一份 `asset-credential.key`，以及一致的 `LIGHTNINGPOM_INTERNAL_TOKEN`
（单机可信环境可留空，但各进程取值必须一致）。

| 服务 | 端口 | 职责 |
|---|---|---|
| `next-access-gateway` | 18081 | 入口：控制台外壳、路由表、agent WSS 会话 |
| `next-identity-access` | 18082 | 租户、账号、登录、引导管理员、会话 |
| `next-asset-operations` | 18083 | Docker/Swarm、命令、文件、传输 |
| `next-pipeline-build` | 18084 | 定义、实例、模板、真实构建引擎 |
| `next-aigc` | 18085 | AI provider、MCP、知识库 |
| `next-observability` | 18086 | 告警、规则、指标、投递 |
| `next-system-config` | 18087 | 租户变量、升级任务、发布通道 |
| `next-audit-service` | 18088 | 审计链读侧 |

**启动顺序（本地逐进程）**

1. 先启动 `identity-access`：用户表为空时由它创建引导管理员，登录 API 也属于它。
2. 再启动其余 7 个服务（可并行；网关按路由表转发）。控制台只访问 `access-gateway` 的 18081。
3. 需要纳管节点或构建时再启动 `agent` 与 `runner`：两者都主动建立出站 WSS 会话，无需入站端口。
4. 最后启动前端：`cd ui && pnpm install && pnpm dev`（Vite 5173）。`/api` 与 `/actuator`
   代理到 `LIGHTNINGPOM_BACKEND`，默认 `http://127.0.0.1:18081`（即接入网关），**不要**
   指向某个单一业务服务。

本地评测可改用 `tools/standalone-up.sh` 一条命令拉起整个 standalone 控制面（缺 jar 时自动打包，
按 identity → gateway → 其余六个的顺序启动并等就绪，状态与日志在 `work/standalone/`）：

```bash
bash tools/standalone-up.sh up      # http://127.0.0.1:18081，admin / admin1234567（首登强制改密）
bash tools/standalone-up.sh status
bash tools/standalone-up.sh down
```

启动顺序与单机最低资源规格见 [deployment.md](docs/runbooks/deployment.md) §3.1 与
[ADR 0013](docs/adr/0013-standalone-orchestration-and-footprint.md)。

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # macOS；其他系统指向你的 JDK 25

# 1. 身份服务优先（空用户表时创建引导管理员）
SERVER_PORT=18082 ./mvnw -B -ntp -pl next-identity-access -am -P standalone spring-boot:run
# 或用打好的 jar：
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN=admin \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD='一段足够长的随机口令' \
  java -jar next-identity-access/target/next-identity-access-2.0.0-exec.jar --server.port=18082

# 2. 接入网关与其余六个服务（一模块一进程）
SERVER_PORT=18081 ./mvnw -B -ntp -pl next-access-gateway -am -P standalone spring-boot:run
# 依次对 next-asset-operations (18083)、next-pipeline-build (18084)、next-aigc (18085)、
# next-observability (18086)、next-system-config (18087)、next-audit-service (18088) 重复执行

# 3. 控制台（Vite，5173，/api 与 /actuator 代理到 18081）
cd ui
pnpm install
pnpm dev
```

若不用 Vite 开发服务而走同源部署，在 `ui/` 执行 `pnpm build`，构建物落在
`next-access-gateway/src/main/resources/static/`，由网关在 <http://127.0.0.1:18081> 提供。
用 `pnpm dev` 时打开 <http://127.0.0.1:5173>，以 `admin` 登录。

本地开发默认不需要二次验证：只有账号主动登记并确认验证器后，登录才要求六位码；只有
部署策略要求时才显式设置 `LIGHTNINGPOM_MFA_ENFORCE_REQUIRED_ROLES=true`。standalone 首次
启动会在数据库旁生成 `asset-credential.key`（0600）。

## 快速开始（Docker）

镜像会从源码编译控制面，并直接提供仓库里已提交的控制台静态资源。

> **适用范围：** 单盒 `compose.yaml`（SQLite 单写者）仅用于试用与单机自用，**不作为生产形态**。
> 生产请使用 `next-dist` 随包提供的 systemd 单元，或集群编排 `compose-cluster.yaml`（MySQL /
> PostgreSQL）并置于 TLS 反向代理之后；详见[生产部署手册](docs/runbooks/deployment.md)。

```bash
cp .env.example .env     # 默认 admin / admin1234567，首次登录强制改密
docker compose up -d --build
```

浏览器打开 <http://127.0.0.1:18081>，用 `admin` / `admin1234567` 登录。这个口令是公开的，
所以首次登录必须先改密：在改完之前，其他接口一律返回 `403 PASSWORD_CHANGE_REQUIRED`。
运行状态都在 `lightningpom-data` 卷挂载的 `/data` 下（SQLite 库、资产密钥、日志、备份、
spool），替换容器不会丢数据。

`LIGHTNINGPOM_ADMIN_PASSWORD` 只在用户表为空时生效。想一开始就用自己选的口令，在第一次
`up` 之前改好 `.env`，并把
`LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE` 设为 `false`。Docker
不会重新构建控制台：改过 `ui/` 源码后，先执行 `pnpm build`，再 `docker compose up --build`。

### 集群编排（MySQL + 可选 Nacos 3.x）

先构建集群镜像，再由 Compose 按依赖链拉起：
`mysql (healthy) → access-gateway (healthy) → identity-access → asset-operations →
pipeline-build → aigc → observability → system-config → audit-service`。Nacos 3.x 只承担可选
配置导入（`lp-gate` 命名空间），**不是**服务注册中心。

```bash
docker build --build-arg MAVEN_PROFILES=cluster -t lightningpom:cluster .
docker compose -f compose-cluster.yaml up -d --build
curl -i http://127.0.0.1:18081/actuator/health
```

## 构建与测试

```bash
# standalone 全门（默认交付）
./mvnw -B -ntp -Pstandalone clean verify

# cluster profile（MySQL/PostgreSQL 方言 + Nacos 模块）
./mvnw -B -ntp -Pcluster clean verify

# 控制台四件套
cd ui && pnpm test:coverage && pnpm check && pnpm typecheck && pnpm build

# 真引擎门（MySQL 26 / PostgreSQL 17+pgvector / 无头 Chrome / 真实 Docker 与 SVN / 运维提供的 Nacos）
bash tools/real-engines.sh mysql
bash tools/real-engines.sh postgres
bash tools/real-engines.sh browser
bash tools/real-engines.sh docker
bash tools/real-engines.sh svn
bash tools/real-engines.sh nacos
```

standalone 门覆盖单测/集成、架构与清点门、wire 契约、迁移 parity、覆盖率门与 `next-dist`
打包。完整门禁表及其局限见 `CONTRIBUTING.md`。

## 文档

- `docs/API.md` / `docs/API.en.md`：HTTP 契约（中英两份）。
- `docs/ROADMAP.md`：公开功能边界与后续优先级。
- `docs/QUALITY-BASELINE.md`：必跑检查、自动契约与已知限制。
- `docs/runbooks/`：运维手册（部署、备份恢复、升级回滚、容量规划、故障处理、证书轮换、系统配置、批量发布）。

## 参与贡献

提交 PR 前请读 [CONTRIBUTING.md](CONTRIBUTING.md)。参与即表示同意
[行为准则](CODE_OF_CONDUCT.md)。

## 安全

漏洞请按 [SECURITY.md](SECURITY.md) 私下报告：Gitee 主仓使用邮件入口，GitHub 镜像使用私有漏洞报告入口。不要开公开 issue。

## 许可证

基于 [Apache License, Version 2.0](LICENSE) 分发。第三方声明见
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。

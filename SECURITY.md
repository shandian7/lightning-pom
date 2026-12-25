# Security Policy

## Supported versions

| Version | Supported |
|---|---|
| `v0.1.0` and later | Yes |
| `v0.0.x` | No — pre-release, no security fixes |

## Reporting a vulnerability

**Do not open a public issue for security reports.** LightningPom is hosted on Gitee
(primary) and GitHub (mirror); report privately through the matching entry below:

- **From Gitee (primary):** in the [Gitee repository](https://gitee.com/pz_lightning/lightning-pom)
  choose **New issue → Security report — Gitee primary (email)**, or email the maintainer
  directly at [2369381988@qq.com](mailto:2369381988@qq.com). Gitee community edition has no
  built-in private vulnerability form, so the issue-chooser entry opens this private email
  channel; never include vulnerability details in a public issue.
- **From GitHub (mirror):** use [GitHub private vulnerability reporting](https://github.com/shandian7/lightning-pom/security/advisories/new)
  (enabled on `shandian7/lightning-pom`; the email above remains an alternative).

Both entries reach the same maintainer.

Please include:

- the affected version and configuration (standalone or cluster);
- a description of the impact and the attacker's required position (unauthenticated,
  enrolled agent, tenant member, platform administrator);
- steps to reproduce, or a proof of concept;
- any logs or stack traces, with credentials and personal data redacted.

Response targets (UTC+8 business days):

- acknowledgement within **3 business days**;
- initial assessment and severity within **7 business days**;
- for accepted reports, a remediation or release plan communicated within **10 business
  days**; the fix timeline depends on severity, complexity and coordination with
  downstream users, with high/critical reports prioritised.

If the report is accepted we will prepare a fix, coordinate a release and credit you
unless you prefer to remain anonymous.

## Scope and expectations

LightningPom is a remote-execution platform. Its security model assumes the control plane
is deployed on infrastructure you operate and that enrolled agents run on machines you are
authorised to manage. The following are **out of scope** by design:

- attacks that require shell access to the host running the control plane or an agent;
- a malicious platform administrator (they can already act with full authority);
- tampering with the machine that stores the database or the asset credential key.

## Authorized use

Deploy LightningPom only on machines you own or are explicitly authorised to manage.
Using it to access systems without authorization is prohibited and may be illegal.

---

## 中文版

### 支持版本

| 版本 | 是否支持安全修复 |
|---|---|
| `v0.1.0` 及以上 | 是 |
| `v0.0.x` | 否 — 预发布版本，不提供安全修复 |

### 报告漏洞

**请勿通过公开 Issue 报告安全问题。** 本仓库同时托管在 **Gitee（主仓）** 与 **GitHub（镜像）**，请从对应平台的入口私下报告：

- **从 Gitee（主仓）报告**：在 [Gitee 仓库](https://gitee.com/pz_lightning/lightning-pom) 点击「新建 Issue」，选择「报告安全漏洞 — Gitee 主仓（邮件）」，或直接发邮件至 [2369381988@qq.com](mailto:2369381988@qq.com)。Gitee 社区版没有内置的私有漏洞报告表单，Issue 选择器中的该入口会引导到邮件私有渠道；请勿在公开 Issue 中披露漏洞细节。
- **从 GitHub（镜像）报告**：使用 [GitHub 私有漏洞报告](https://github.com/shandian7/lightning-pom/security/advisories/new)（`shandian7/lightning-pom` 已开启；也可改用上面的邮箱）。

两个入口都会到达同一维护者。

请在报告中尽量包含：

- 受影响的版本与部署形态（standalone 或 cluster）；
- 影响说明，以及攻击者需要具备的位置（未认证、已注册 agent、租户成员、平台管理员）；
- 复现步骤或概念验证；
- 相关日志或堆栈（请先脱敏，去掉凭据与个人数据）。

响应时间目标（UTC+8 工作日）：

- **3 个工作日**内确认收到报告；
- **7 个工作日**内给出初步评估与严重级别；
- 对确认受理的报告，**10 个工作日**内沟通修复或发布计划；实际修复时间取决于严重程度、复杂度与下游协调情况，高危/严重问题优先处理。

报告被确认后我们会准备修复、协调发布，并默认在致谢中署名（除非你希望匿名）。

### 范围与边界

LightningPom 是远程执行平台。其安全模型假设控制面部署在你自行运营的基础设施上，已注册的 agent 运行在你获授权管理的机器上。以下情况**不属于**安全响应范围：

- 需要先拿到控制面或 agent 所在主机 shell 权限的攻击；
- 恶意平台管理员（其本身已具备完整权限）；
- 对数据库所在主机或资产凭据密钥所在主机的篡改。

### 授权使用

请只在自有或明确获授权的机器上部署 LightningPom。未经授权使用本平台访问其他系统是被禁止的，并可能违法。

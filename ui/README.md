# LightningPom 操作员界面（`ui/`）

React + TypeScript + Vite + Ant Design 6 控制台，构建产物提交到
`next-access-gateway/src/main/resources/static/`，随接入网关的 exec jar 出厂。

## 关键约束

| 事项 | 约定 |
|---|---|
| 技术栈 | 函数组件 + hooks、`react-dom/client`、TypeScript、Vite、pnpm |
| UI 框架 | Ant Design 6（`antd` + `@ant-design/icons`） |
| 主题与密度 | 亮/暗可切换，默认紧凑；暗色使用 `darkAlgorithm`，`compactAlgorithm` 常开；初始值跟随 `prefers-color-scheme`，操作员选择记在 `localStorage` |
| 形态 | 同源部署，不需要 CORS；会话 cookie + CSRF |
| 开发连法 | `pnpm dev` + Vite 同源代理 `/api` → 后端（默认 `http://127.0.0.1:18081`，可用 `LIGHTNINGPOM_BACKEND` 覆盖） |
| 界面语言 | 操作员选择并记住：`localStorage` 的 `lightningpom-locale`，默认中文，不告诉后端；文案集中在 `src/i18n/` |
| 后端 `error` | 机器可读码 `code` 决定界面文案，英文散文原样显示、不翻译 |
| 格式与 lint | Biome 做 lint 与格式检查；`pnpm check` 还执行 UX 反模式门禁（禁止手填内部 id、裸露 UUID、裸枚举 key）、排版/内联样式守卫、组件体积与重复率门禁 |

## 本地命令

```bash
# 后端（仓库根，JDK 25）
mvn -B -ntp -o -pl :next-access-gateway -am package -DskipTests
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN=localadmin \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD='一段足够长的口令' \
  java -jar next-access-gateway/target/next-access-gateway-2.0.0-exec.jar --server.port=18081

# 前端
cd ui && pnpm install && pnpm dev      # http://127.0.0.1:5173，/api 走同源代理
pnpm build                             # 产物写进控制面的 static/ 槽，需要与源码一起提交
pnpm typecheck
pnpm check                             # Biome + UX 反模式 + 样式/体积/重复率门禁
pnpm test:coverage                     # Vitest + V8 覆盖率
pnpm check:bundle                      # 交付侧 bundle 预算
pnpm clone:check                       # jscpd：100 token / 5 行，重复行占比上限 2.8%
```

引导管理员登录名统一使用 `LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN`：`application.yml`
的占位符与 Spring relaxed binding 读的是同一个名字；口令走
`LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD`。

## 浏览器 e2e

`pnpm e2e:gate` 覆盖六条核心浏览器判据：未登录首屏渲染登录表单；登录后未知 `/api/`
路径返回 404 + `UNKNOWN_PATH`，点退出后 204 回到登录屏；390×844 下导航收进页头抽屉且页面
不横向溢出；同一手机视口开启伪本地化 lens 后 alerts / builds / transfers / org / agents
五个屏不横向溢出；真实 API 创建的流水线能打开图编辑器、版本面板并导出 JSON；运行图能展示
矩阵实例并只重试目标实例。

`pnpm e2e:a11y` 另有九条场景：七条 axe 扫描（登录、纳管 Modal、13 个路由屏、403 + 移动导航、
角色 Drawer + Select portal、reduced-motion、Increase Contrast）与两条版式守卫（16 个路由屏
可见文字不得低于 12px，11px 只留给等宽 page code；390×844 在 100% / 150% / 200% 字号下页头
保持紧凑、偏好抽屉不出屏、KPI 双列在 100% 成立）。`role-editor.e2e.mjs` 覆盖角色新建、菜单/
动作合并与删除回归；`pnpm e2e` 还会跑 `terminal.e2e.mjs`（需要 SSH 主机）。全部用例走
`playwright-core`，`pnpm install` 不下载浏览器。

`-P standalone,ui-tests` 的 `UiE2eGateTest` 会用临时 SQLite 库与引导管理员在随机端口启动真实
控制面，查找本机 Chrome 并以无头模式运行 `console.e2e.mjs`、`a11y.e2e.mjs` 与
`role-editor.e2e.mjs`，要求无 skip、核心 `# pass 6`、a11y `# pass 9`、角色 `# pass 2` 且
`# fail 0`。门禁机器需要 Chrome 与 `ui/node_modules`；门禁不重新构建前端，读的是已提交的
`static/` 槽，源码与槽的一致性由 `UiSlotFreshnessTest` 检查。

手动复现门禁用例时，控制面与 Chrome 可按下面准备；脚本优先连 `LIGHTNINGPOM_E2E_CDP`
（默认 `http://127.0.0.1:9222`），连不上再自行启动本机 Chrome：

```bash
LIGHTNINGPOM_DB='jdbc:sqlite:/absolute/path/to/lightningpom-e2e.db' \
LIGHTNINGPOM_PIPELINE_GRAPH_EDITOR_ENABLED=true \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN=localadmin \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD='一段足够长的口令' \
  java -jar next-access-gateway/target/next-access-gateway-2.0.0-exec.jar --server.port=18081

"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" \
  --remote-debugging-port=9222 --user-data-dir=/tmp/lightningpom-e2e-chrome

LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' pnpm e2e:gate
LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' pnpm e2e:a11y
LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' node --test e2e/role-editor.e2e.mjs
LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' \
LIGHTNINGPOM_E2E_SSH_HOST=… LIGHTNINGPOM_E2E_SSH_PORT=22 \
LIGHTNINGPOM_E2E_SSH_USER=… LIGHTNINGPOM_E2E_SSH_PASSWORD=… pnpm e2e
```

手动跑时缺少 Chrome、控制面凭据或 SSH 目标会明确跳过并打印原因，不会假绿；终端用例会在
资产页新建并探测资产、钉住指纹，再打开终端输入 `echo`，断言 xterm 读到输出。

## 契约边界

1. **登录本身是一次写**：先 `GET /api/v1/csrf` 取 token，再 `POST /api/v1/login`，否则安全链直接 403。
2. **语义在状态码与 `code` 上，不在文字里**：`error` 供人阅读，同一句可能对应多种原因。操作员看到的
   `detail` 由 `code` 选择；没有 `code` 时退回按状态码显示，不解析响应文本。`PASSWORD_CHANGE_REQUIRED`
   会导航到改口令屏；`FORBIDDEN` 不会。错误码目录见 `docs/API.md` 与 `docs/API.en.md`。
3. **有一种失败没有状态码**：控制面未启动或端口不可达时 `fetch` 直接 reject，`src/api/core.ts` 将所有
   请求收进 `call()`，未应答归为 `unreachable`，界面以“操作员提示 + 技术原因”两行展示。
4. **读数会旧**：运行中命令表的新鲜度是一个心跳周期；运维摘要中窗口型数字带下界语义；角色变更在下一
   个请求生效。

## 与后端门禁的耦合

- 挂载点 `id="lightningpom-shell"` 由 `next-archtests` 的交付断言检查；保留这个 id。
- `<noscript>` 中的 `docs/API.md` 字面量由 `SpaShellTest` 检查；保留该引用。
- `/assets/shell.css` 通过 `public/` 原样拷贝、不加哈希；`SpaShellTest` 要求真实存在的资源按自己的
  字节返回，而不是被 SPA 回落替换。该文件只保留字体栈与脚本运行前的首帧样式。
- 每次前端构建都会改变 `assets/index-<哈希>.js` 文件名，并更新
  `next-access-gateway/src/main/resources/build/ui-src.stamp`。修改 `ui/src` 后必须执行 `pnpm build`
  并提交刷新的 `static/` 槽与 stamp；`UiSlotFreshnessTest` 会独立重算摘要并核对源码与槽的一致性。
  该检查不证明构建产物字节可复现。

## 文案与语言

`src/i18n/i18n.ts` 是唯一读取口，`src/i18n/messages-zh.ts` 与 `src/i18n/messages-en.ts` 是两册文案。
中文册导出 `MessageKey`，英文册类型为 `Record<MessageKey, string>`，缺键或多键都会在 `pnpm typecheck`
失败。带变量的句子使用 `{name}` 占位。`document.documentElement.lang` 与 `document.title` 随语言切换，
antd `ConfigProvider locale` 同步更新。

页眉的 `中文` / `English` 切换标题各用自身语言书写，不进文案目录，是英文模式下唯一保留的中文字。
`when()` 使用 `localeTag()` 而非固定 `zh-CN`。后端 `error` 不进入目录；前端 `Failure` 的
`message`/`detail` 使用 `Sentence`（契约/浏览器/数据值直接展示，本地文案用 `{ key, params }`），渲染时
解析，切换语言后已显示的告警随之更新。

`index.html` 中脚本执行前的首帧 `<p>` 与 `<noscript>` 无法由 JS 机制翻译；`<noscript>` 还承担
`SpaShellTest` 对 `docs/API.md` 字面量的检查。

## 界面结构

`src/` 按 `api/ components/ screens/ hooks/ i18n/ test/` 分层，屏幕子组件放在 `screens/<screen>/`。
`App` 以 `lazy` + `Suspense` 按屏加载，`ErrorBoundary` 在 `main.tsx` 兜住渲染异常。所有分页列表统一
返回 `{records, total, size, current, pages}`，由共享 `PageBar` 翻页。`pnpm test:coverage` 带 V8
覆盖率下限（当前基线 74.81% 行覆盖，四项阈值均为 65%，2026-12-24 测得）；
`UiContractFreshnessTest` 生成的 `API_RECORD_FIELDS` 在编译期与手写类型对账，并在运行期检查关键字段。

当前有 13 个顶级菜单屏（首页 + AI、机器、资产、脚本、构建、流水线、仓库、告警、审计、组织、系统、
升级），另有「我的账号」屏。主要能力分布如下：

- **登录与我的账号**：会话探测 → 取 CSRF → 登录 → MFA 验证 → 强制改口令 → 登记验证器。账号屏包含
  二次验证卡（登记、关闭；OWNER/OPERATOR 关闭入口仅说明重置路径）与个人审计轨迹、OIDC 绑定卡片。
- **AI**：会话式流式聊天（SSE、可停止、Markdown 渲染与复制）、模型选择、模型目录与租户凭据管理；
  系统屏包含 MCP 客户端注册与知识库文档/检索基准页签。
- **机器**：机器列表、身份详情、共享镜像表的运行中命令、同步命令派发与中止指令状态、批量命令抽屉、
  资源历史、常驻服务、文件卡、标签筛选、使用量、agent 自升级与节点概览。
- **审计与运维**：运维摘要/监控面、使用量趋势、审计链正反向翻页、完整详情与哈希校验。
- **纳管与撤销**：生成一次性纳管码；撤销机器需二次确认，已撤销机器保留在册并断开连接。
- **文件与传输**：传输台账、文件推拉、取消在途传输；仅在窗口可见且存在在途工作时轮询。
- **资产**：SSH 资产、凭据不回读、主机指纹探测/重置；浏览器终端；文件浏览/文本编辑/上传下载/
  权限修改；zip 压缩与归档解压；回复保存带 `sha256` 防覆盖冲突。
- **脚本库**：脚本创建/编辑（`SHELL` 或 `ARGV`）、同步执行、执行历史、外部令牌触发。
- **构建**：Git/SVN 仓库凭据、构建配置、日志/发布/停止、webhook、发布批次历史、步骤日志、发布撤销
  与回滚。
- **组织**：租户切换/新建、成员与角色授予/撤销、停用/重置、会话列表与逐出、租户环境变量。

机器/runner 注册门与少量单条读路由（如 `GET /assets/{id}`、`GET /scripts/{id}`）目前没有单独界面入口。

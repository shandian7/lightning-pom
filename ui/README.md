# LightningPom 操作员界面（`ui/`）

前端工程的家。技术栈与交付形状都是定下来的，不是这里自己选的：

| 定过的 | 内容 | 依据 |
|---|---|---|
| 技术栈 | React 当前主流栈：函数组件 + hooks、`react-dom/client`、TypeScript、Vite | 用户 2026-11-07 |
| UI 框架 | **Ant Design 6.7**（`antd 6.7.0` + `@ant-design/icons 6.3.4`，当场 `pnpm view` 量的当前主版本），要求"精美专业" | 用户 2026-11-07 拍 |
| 主题与密度 | **亮/暗可切换 + 默认紧凑**：暗色走 `darkAlgorithm`，`compactAlgorithm` 一直开着（机器列表、命令、审计都是密屏）；初始值跟随系统 `prefers-color-scheme`，操作员点过一次之后以 `localStorage` 里那份为准 | 用户 2026-11-07 拍 |
| 形态 | 同源部署（因此后端不需要 CORS），会话 cookie + CSRF | 用户 2026-11-07 |
| 产物去处 | `pnpm build` 的结果**提交进** `next-access-gateway/src/main/resources/static/`，随接入网关的 exec jar 出厂 | `D1`（用户 2026-11-07 拍），落地见 `T109`/`T110` |
| 开发连法 | `pnpm dev` + Vite 同源代理 `/api` → 后端（默认 `http://127.0.0.1:18081`，可用 `LIGHTNINGPOM_BACKEND` 覆盖） | 用户 2026-11-07 拍 |
| 包管理 | pnpm | 用户 2026-11-07 拍 |
| 界面语言 | **操作员选择并记住**：`localStorage` 一个键，默认中文，不告诉后端（`Principal` 没有 locale 位）；文案全进一套目录 | 用户 2026-11-08 拍，落地见 `T119` |
| 后端那句 `error` | **加机器可读码、散文不翻译**：`code` 已随 `T118` 落地，英文散文原样显示 | 用户 2026-11-08 拍 |
| 格式与 lint | **Biome 2.6 + UX 反模式门禁**：`pnpm check` 一次跑 lint、格式检查和 `check-ux-antipatterns.mjs`（禁止手填内部 id、裸露 UUID、裸枚举 key），接进 `-P standalone,ui-tests` 那扇门前端门;`useExhaustiveDependencies` 只保留"缺依赖"那一半（"多余依赖"是刻意的触发键，配置里关掉） | 用户 2026-11-10 拍;原选 ESLint+Prettier，因 typescript-eslint 8.72 拒绝 TypeScript 7.0 改为 Biome（`T166`）；UX 门禁 2026-12-06 加入 |

## 跑起来

```bash
# 后端（仓库根，JDK 25）
export JAVA_HOME=…/jdk-25.0.5.1+2/Contents/Home
mvn -B -ntp -o -pl :next-access-gateway -am package -DskipTests
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN=localadmin \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD='一段足够长的口令' \
  java -jar next-access-gateway/target/next-access-gateway-1.0.0-exec.jar --server.port=18081

# 前端
cd ui && pnpm install && pnpm dev      # http://127.0.0.1:5173，/api 走同源代理
pnpm build                             # 产物写进控制面的 static/ 槽，需要与源码一起提交
pnpm typecheck
pnpm check                             # Biome：lint + 格式检查 + UX 反模式门禁（pnpm format 就地修格式）
pnpm clone:check                       # jscpd：100 token / 5 行，重复行占比上限 2.8%（质量 profile 的一半，见 HANDOFF 台账 T315）
```

引导管理员的登录名统一用 `LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN`：`application.yml` 的占位符与 Spring 的 relaxed binding 读的是同一个名字，没有第二个优先级更高的写法；口令仍走 `LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD`。

## 真浏览器 e2e（前端门禁的一部分；SSH 那一格仍是手动）

`pnpm e2e:gate` 是六条核心浏览器判据：未登录首屏真的画出登录表单；登录后未知 `/api/` 路径回 404 + `UNKNOWN_PATH`，点退出后 204 让界面回到登录屏；390×844 下导航收进页头抽屉、侧栏消失且页面不横向溢出；同一个手机视口打开伪本地化 lens 后，alerts / builds / transfers / org / agents 五个屏仍不横向溢出；真实 API 创建的流水线能打开图编辑器、版本面板并导出 JSON；运行图能展示矩阵实例并只重试目标实例。`pnpm e2e:a11y` 另有九条浏览器场景：七条 axe 扫描（登录、纳管 Modal、13 个路由屏、403 + 移动导航、角色 Drawer + Select portal、reduced-motion、Increase Contrast）与两条版式守卫（16 个路由屏可见文字不得低于 12px 字号下限，11px 只留给等宽 page code；390×844 在 100% / 150% / 200% 字号下页头保持紧凑、偏好抽屉不出屏、KPI 双列在 100% 成立）。这两条守卫守着 `compactAlgorithm` 的字号回落与根 `zoom` 下媒体查询看不到实际布局宽度两个坑（详见 `theme.ts` / `styles.css` 注释）。`role-editor.e2e.mjs` 有两条角色新建/菜单与动作合并/删除回归；`pnpm e2e` 还会跑 `terminal.e2e.mjs` 那一条需要 SSH 主机的用例。它们都走 `playwright-core`，`pnpm install` 不下载浏览器。

**`ui-tests` 现在依次跑核心六条、axe/版式九条和角色两条。** `mvn -B -ntp -pl :next-access-gateway -am -P standalone,ui-tests test` 里的 `UiE2eGateTest` 会：

1. 用临时 SQLite 库与引导管理员在本机随机端口起一个真控制面；
2. 自己找 Chrome 并以无头模式启动（`LIGHTNINGPOM_E2E_CHROME` 可指定路径；macOS、Linux、Windows 的常见安装位置都会找）；
3. 以 `LIGHTNINGPOM_E2E_REQUIRED=1` 分别运行 `console.e2e.mjs`、`a11y.e2e.mjs` 和 `role-editor.e2e.mjs`，断言无 skip、核心 `# pass 6`、a11y `# pass 9`、角色 `# pass 2` 且 `# fail 0`。任一案违规或失败都会让门禁变红。

因此**门禁机器现在需要一台 Chrome**；缺 Chrome、缺 `ui/node_modules` 或浏览器用例失败都会让这条门禁红，而不是跳过。门禁不重新构建前端，读的是已提交进控制面的 `static/` 槽；源码与槽的一致性仍由 `UiSlotFreshnessTest` 负责。

手动跑同一批断言（例如在没装 Chrome 的机器上改用一台已经开着的 Chrome）时，控制面与 Chrome 仍按老办法准备；脚本会先试 `LIGHTNINGPOM_E2E_CDP`（缺省 `http://127.0.0.1:9222`），连不上再自己启动本机 Chrome：

```bash
# 1) 控制面，带引导管理员（与第 3 步的凭据同名）。
# 手动复现门禁请用全新临时库：已有库的 localadmin 口令可能不是本次环境变量值，登录会被拒。
# graph-editor 能力默认关闭；第 5 条编辑用例会检查图编辑器画布，所以手动跑也要显式打开。
LIGHTNINGPOM_DB='jdbc:sqlite:/absolute/path/to/lightningpom-e2e.db' \
LIGHTNINGPOM_PIPELINE_GRAPH_EDITOR_ENABLED=true \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN=localadmin \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD='一段足够长的口令' \
  java -jar next-access-gateway/target/next-access-gateway-1.0.0-exec.jar --server.port=18081

# 2) Chrome 开远程调试（可选；不启动时脚本会自己找 Chrome）
"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" \
  --remote-debugging-port=9222 --user-data-dir=/tmp/lightningpom-e2e-chrome

# 3) 跑核心、axe 与角色三组门禁；要连 SSH 那一条就把 SSH 变量也给上
LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' pnpm e2e:gate
LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' pnpm e2e:a11y
LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' node --test e2e/role-editor.e2e.mjs
LIGHTNINGPOM_E2E_LOGIN=localadmin LIGHTNINGPOM_E2E_PASSWORD='同一段口令' \
LIGHTNINGPOM_E2E_SSH_HOST=… LIGHTNINGPOM_E2E_SSH_PORT=22 \
LIGHTNINGPOM_E2E_SSH_USER=… LIGHTNINGPOM_E2E_SSH_PASSWORD=… pnpm e2e
```

手动跑时没有 Chrome、没给控制面凭据或没给 SSH 目标，相关格会**明确跳过并打印原因**，不假绿；终端那一格会在资产页新建一条资产、探测并钉指纹，再开终端输入 `echo`，断言 xterm 里读到输出。

## 契约里四条会咬人的地方（都实测过，别绕过）

1. **登录本身是一次写**：先 `GET /api/v1/csrf` 拿 token，再 `POST /api/v1/login`，否则被安全链直接 403。
2. **语义在状态码上，不在文字里**：`error` 那句话是给人看的，同一条句子可能装两种原因；未知路径的 404 甚至可能带 Boot 自己的文档体而不是这个字段。**操作员那句话（`detail` 那一行）由 `code` 选**（`T120`，用户 2026-11-08 拍）——403 因此有四种说法、400 有五种，而不是各自一句"做不了这件事"；回答里没有 `code` 时退回按状态码那一句，屏幕上也不显示那个码。**两条都不许解析文本**：要区分"没 token"和"角色不够"，靠的是回答里那个标识，不是句子（见 `src/api/core.ts` 里 `CODED` 那张表）。**还有一件事是行为不是措辞**：`PASSWORD_CHANGE_REQUIRED` 会把你带到改口令那一屏，因为那种回答说的就是"其他路都会拒"（`docs/API.md` 的错误契约）；`FORBIDDEN` 不会——它没说你欠什么。
3. **有一种失败没有状态码**：控制面没起、端口连不上时 `fetch` 直接 reject 一个 `TypeError`，那一刻还不存在任何 HTTP 语义。`src/api/core.ts` 把每一次请求都收进同一个 `call()`，没应答的那种回答归为 `unreachable`——界面上是"操作员的一句话 + 技术原因两行"，而不是只有浏览器控制台看得见的一次 reject。
4. **读数会旧**：运行中命令表的新鲜度就是一个心跳周期；运维摘要里窗口型数字是下界；角色变更在当前会话里不立刻生效。

## 与后端门禁的三处耦合（改这里之前先看这三条主张）

- 挂载点的 `id="lightningpom-shell"` 是 `next-archtests` 那条交付断言认的东西；换页面结构可以，**去掉这个 id 会让门禁红**。
- `<noscript>` 那句里 `docs/API.md` 这个字面量是 `SpaShellTest` 认的"页面会说明契约在哪"；把这句换掉同样会红。
- `/assets/shell.css` 走的是 `public/`（原样拷贝、不加哈希），因为 `next-access-gateway` 的 `SpaShellTest` 钉住了"真实存在的资源按自己的字节回去，而不是被 SPA 回落换成页面"。这个文件现在只剩两件事：字体栈，与脚本运行前那一帧的样式——`T113` 把占位外壳时代的 `input`/`button`/`label` 元素级样式删掉了，因为 antd 渲染的正是同一批裸元素，留着就是两套样式在同一个控件上抢。

另外一条不是主张而是必然：`assets/index-<哈希>.js` 的文件名每次构建都会随内容变，所以**改一次前端就多两处 diff**：那只名字，加 `next-access-gateway/src/main/resources/build/ui-src.stamp` 里那份输入摘要。**"只改了 `ui/src` 没重新 build"从今天起是构建红**：`pnpm build` 的插件写下摘要，`next-archtests` 的 `UiSlotFreshnessTest` 在 Java 侧独立重算再对账（`UiSlotFreshnessTest`）。它证明的是"槽与源码是一对"，**不证明产物字节可复现**——那仍是另一件事。

## 文案与语言（`T119`）

**一套机制，两册目录。** `src/i18n/i18n.ts` 是唯一的读取口，`src/i18n/messages-zh.ts` 与 `src/i18n/messages-en.ts` 是两册文案。**键集合只有一个主人**：中文册导出 `MessageKey`，英文册的类型是 `Record<MessageKey, string>`，所以**少一条英文是编译错误，多一条中文没有的键也是编译错误**——`pnpm typecheck` 就是这条主张的机器，不需要再写一份名单。带变量的句子写成 `{name}` 占位（`t('revoke.done', { name })`），不是把句子拆成两半拼。

**语言从哪来**：`localStorage` 的 `lightningpom-locale`，与主题那个键同形；默认中文，**没选过就不写这个键**（默认是常量，不需要钉住）。`document.documentElement.lang` 与 `document.title` 跟着变，antd 的 `ConfigProvider locale` 也跟着变。**后端一个字都不知道**：这是前端偏好，契约里没有 locale 位。

**页眉那两个切换的标题故意不翻译**：`中文` / `English` 各用自己的语言写，因为读不懂当前屏幕的人也得找得到自己那一种。它们是全站唯一不进目录的文案，也是英文模式下唯一剩下的中文字——验收判据因此钉的是**名单恰好等于 `['中文']`**，不是"少于 N 行"。

**时刻跟着语言走**：`when()` 用 `localeTag()` 而不是写死 `zh-CN`——中文日期带 `年/月/日`，写死的话英文屏幕上全是中文字。

**后端那句 `error` 不进目录**：它按到达的样子显示（`T118` 定的：加 `code`、散文不翻）。`Failure` 的 `message`/`detail` 因此是 `Sentence`——要么是 `{ text }`（契约的、浏览器的、或一个数据值），要么是 `{ key, params }`（我们的）。**在渲染那一刻才解析**，所以切换语言时已经在屏上的那条告警也跟着变，而不是停在请求失败时那种语言。

**同一张卡片说两件不同的事（`T123`）**：改口令那一屏的段落分两种——`owed` 是"口令一直是别人替你设的"，`refused` 是"这个口令在你使用期间被管理员重置了"。这个区分不是文案自己发明的：它是 `Screen` 上的 `why` 字段，一个来自会话探测，一个来自 `T121` 那次换屏。

**这张卡片还说"是谁、什么时候动的"（`T127`）**：卡片挂载时读一次 `GET /api/v1/me/events`（`docs/API.md` 的 `/me/events` 契约），在返回的那一段链里找最近一次 `identity.password.reset`，段落下面因此多一行"是 {name} 在 {at} 重置了你的口令"。四种处境各说各的话：**认得出那个人**→名字与时刻；**认不出**→打账号 id，不编一个名字；**这一趟在走到链头之前就停了**（`complete=false`）→另起一行说"只从链的末尾往回读到 {read} 条"——那趟走的是链的**末尾**（`T145` 起倒着走、最多收 50 条自己的行），所以最近那次重置就在读回来的这一段里，更旧的改动才可能没被读到，这一行不许被读成"没人重置过"；**这个问题问不出答案**（请求没被答，或答了一个 4xx/5xx）→一句"这一问现在没有答案——这不等于没人动过你的口令"，而不是沉默。至于创建时就把口令发给你的那一种（链上没有重置行），这行**不出现**：那是上面那句 `owed` 一直在回答的问题，这一行要说的是另一件事。

**`T137` 给这张卡片补的三件**：①**读回前这段不渲染**——读取通常几十到几百毫秒，一句闪一下就被替换的"正在问"是噪音，失败时另有"没有答案"那句兜底，挂住时宁可安静也不留一句没人兑现的承诺；②**"谁把第一道口令交给你"也在这一段里**——读的那条路从 `T137` 起同时匹配 `user/<id>` 与 `user/<登录名>` 两个目标，所以 `identity.user.create` 那行（创建事件把登录名记进 target，这是链上"一个前缀、两套 id 空间"的那批）读得到了，卡片加一行"是 {name} 在 {at} 把这个账号的第一道口令交给你的"，认不出就打 id；**bootstrap 那一行单独一句**（actor 是文本 `system`，不是这个名册能起名字的账号，所以它说部署、不编人名）；③**"已登录"那一屏列自己名下的事**——同一份读，列表呈现：动作原文（与审计屏同一口径，词表不翻译）、时刻、执行人（名字，认不出就给 id），截断时带同一族的"只读到 {read} 条"。

**机制到不了的地方，明写**：`index.html` 里脚本跑之前那一帧的 `<p>`、以及 `<noscript>` 那句，都是"没有脚本"时才看得见的文案，任何 JS 机制都翻不了它们；后者还被 `SpaShellTest` 钉着 `docs/API.md` 那个字面量，所以本来也不该动。

**验收是真浏览器量的**（仪器与证据在仓库外），而且**跑的是两棵真构建**：搬迁前那一棵另外用 detached worktree 检出并打包，不靠散文当基线。中文侧五屏之外还走开机器的面板、铸一个纳管码、弹出并真的执行一次撤销，再回到传输屏——10 组 × (可见行, `title`) 共 20 格全部 `gone=0`，切换器之外没有新增。英文侧同样的步骤里，中文行集合恰好是 `['中文']`（`title` 同），`lang=en`，且切换一次之后刷新仍在那种语言。

## 目前做到哪

13 个顶级菜单屏（首页 + AI、机器、资产、脚本、构建、流水线、仓库、告警、审计、组织、系统、升级），另有「我的账号」屏。M12–M15 的界面补片都长在既有屏或机器面板里，不新增顶级菜单；0.3.0 的 AI 屏是新增的顶级菜单，MCP 客户端与知识库挂在系统屏的页签里。

- **登录链路**：会话探测 → 取 CSRF → 登录 → 已登记 MFA 时输入验证器六位码（同一份凭据再提交一次）→ 欠改口令时强制改口令 → 角色要求但未登记时先登记验证器 → "我是谁、在哪个租户、有哪些角色"；页眉有亮/暗切换，选择记在 `localStorage`。**「我的账号」屏（`T207`）**在身份卡下方有二次验证卡：显示已登记/未登记与角色是否强制，可登记（密钥 + otpauth 链接 + 确认码；不引二维码依赖）或由 OBSERVER 用当前码关闭；OWNER/OPERATOR 的关闭入口不提供并说明只有 OWNER 能重置。
- **AI 这一屏**（`src/screens/ai/AiScreen.tsx`，0.3.0）：聊天页签按会话流式读取回答（SSE、可停止、保留 Markdown 渲染与复制），模型下拉只列当前租户可用的 provider/model；模型页签按权限分两层——平台管理员维护 provider 目录与模型，租户 OWNER/被授权者选择本租户的凭据与默认模型。**系统屏新增两个页签**：MCP 客户端注册（明文令牌只显示一次，之后只有前缀，可测试与撤销）与知识库（文档录入、删除，以及同一查询在 VECTOR / FULLTEXT / HYBRID 三种模式下的并排检索基准）。
- **机器这一屏**（`src/screens/Agents.tsx`，`T113`）：机器表（名称 / 版本 / 最近心跳 / 在册或已撤销）→ 点开一台看它的身份 → **正在跑的命令**（读的是每实例共享的镜像表）→ 派发一条命令（`argv` 一行一个参数、工作目录、超时上限 600000ms、环境变量 `KEY=VALUE`）→ 结果卡（退出码、stdout/stderr 的摘要与字节数、截断与超时标记）。**派发是同步等待**，所以"中止"按钮在等待期间必须还能点——这一条今天有断言守着。机器多选后有**批量命令抽屉**（`src/screens/agents/BatchDrawer.tsx`，M12-2）：选脚本模板、并发 1..10、超时 1..30 分钟、按目标看状态，批次历史里可查看与取消（只停未派发的目标）。**批量变量（M15-3，`T297`/`T298`）**：抽屉里可填 ≤32 个明文变量（`NAME=值`）与 ≤8 个密钥引用（`占位名=资产 id`），派发时复用 `RunScriptUseCase` 的同一合并点（租户值 → 运行参数 → `secretRefs`），审计只记数量、不记值。机器面板底部还有**资源历史卡**（M13a-4）：1h / 6h / 24h / 7d 四个窗口，读 5 分钟桶，画 CPU / 内存 / 磁盘三条曲线；没有样本的窗口显示"这段时间没有样本，不补 0"，单个指标缺席也只画空卡；读失败走独立失败槽，不擦掉实时卡与命令结果。

**常驻服务卡**（M14-6，机器面板）：按当前机器列出服务定义与最近运行态，提供启停/重启、新建/编辑、删除回显、日志尾部与按名清空；写操作受 `MANAGE_SERVICES`。有环境变量的服务暂不显示编辑（读面只回 `hasEnvironment`，编辑会清空）。**M15 的机器面板补片**：文件卡（只读 roots/browse/text/content，`T301`；写面 write/mkdir/rename/chmod/delete，`T304`）、标签筛选（`T303`）、使用量卡（`/ops/usage` 的当前计数与 7/30 天趋势）、agent 自升级控制台（预检/发起/历史，`T306`）与节点概览（`T305`）；这些都不新增顶级菜单。
- **中止指令的下落**（`T188`，在机器这一屏里）：中止返回 `recorded` 之后自动读一次 `GET …/commands/{id}/instruction`，显示四态标签（`PENDING` 待投递 / `DELIVERED` 帧已送出 / `EXPIRED` 一天窗口内没人投递 / `ABSENT` 没有痕迹）与「再问一次」按钮；`DELIVERED` 旁边明写**只说帧送出去了，不声称命令已停、更不声称已执行**。空列表另有持久能力位说明是「闲着」还是「从未广告过上报」（`T187`），读数自带服务端 `observedAt` 与心跳周期（`T175`）。
- **审计与运维这一屏**（`src/screens/Audit.tsx`，`T114`）：三个页签，各自是一个 hash 段（`#/audit/ops|usage|chain`，可直链、刷新后仍停在那一段；不在屏上的页签不挂载，因此也不读、不轮询）。**运维摘要**（账号 / 机器 / 传输三组数，外加两个可选上限——填了才算"问过阈值"，再加一行「本实例最近一次清理丢掉的中止指令条数」）、**使用量**（`/ops/usage` 的当前计数与 7/30 天趋势）、**审计链**（从页底起、新到旧，`更早的 50 条` 反向翻页，展开一行给完整详情与两个哈希）。**补片（`T195` 之后）把两处子功能接上**：运维卡右上可在「摘要 / 监控面」之间切换，监控面读 `/ops/watch`、去掉四项账号数，并明写它是轮询面而不是推送；审计卡右上可在「最新在前 / 链头在前」之间切换，后者用 `/audit` 从 seq 0 正向翻页，按钮是「向前翻」，读的是同一份链的另一端。四条口径是照契约写的，不是界面自己判断的：`complete=false` 时传输那三个数带下界标记；`flags` 为空要分清"问过都没破"与"没人问过"；页面上那句 `intact` 只覆盖读到的那一页，整条链要问 `/audit/health`，而它 `complete=false` 时不等于全链验过；反向翻页发的是**手里这一页最老的那个 seq**，不是服务端默认那个 `Long.MAX_VALUE`（JS 装不下它）。**这一屏不替操作员判定 `activeOwners`**：写的人明确说过零 OWNER 由那条写自己的守卫保证，界面只把"有机器"与"可用 OWNER"并排放。

- **纳管与撤销这一屏**（`src/screens/Enroll.tsx`，`T115`）：上半铸**纳管码**（机器名 ≤64 字、有效期 1–3600 秒），铸出来的明文**只在这一屏里活着**——库里存的是摘要，所以它不进 `localStorage`，离开再回来这一格是空的；再铸一个会明说被换掉的那串在过期之前仍然有效。下半是**撤销机器**：先问再动手（第一次点击只弹确认、不发 `DELETE`），撤销之后行还在、带 `revokedAt`，会话被断开，机器那一屏因此不再让这台机器被点开派发。**两条写都是 OWNER 独有**，界面不复制后端的授权表（那会是第二份会漂的事实），所以别的角色点下去会拿到 403 的那句话，而不是一个假装能点的按钮。

- **文件与传输这一屏**（`src/screens/Transfers.tsx`，`T116`）：选一台机器 → **传输台账**（方向 / 状态 / 字节 / 摘要 / 开始于 / 最近字节，展开一行给路径摘要与三个时刻戳）→ **推一个文件出去**（multipart，根目录 id 与相对路径由操作员填）→ **拉一个文件回来**（字节流下载，浏览器对收到的字节算 SHA-256 给操作员和台账比）→ 对在途传输**取消**（先问再动手，202 只说"已告知对方停下"，终态由驱动线程写）。**没有推送通道**：台账是读出来的，屏上明说。**刷新是有条件的**（`T180`）：回到窗口或标签页可见时重读，只有屏上真有在途工作且标签可见时才每 5 秒轮询，隐藏标签不轮询；刷新按钮旁显示本屏最近一次**成功**读完成的时刻，超过 30 秒没有成功读过就标「可能已旧」。

- **资产这一屏**（`src/screens/Assets.tsx`，`T155-a`）：租户内的 SSH 主机。凭据只在新建/编辑时进来，读面没有秘密字段；编辑时凭据留空表示不改。第一次「探测」只连接与认证、不开 shell，并钉住主机指纹；之后指纹不一致会在送出凭据前拒绝，人工核对后才能「重置指纹」。**同一行有「终端」**（`src/screens/Terminal.tsx`，`T155-b`）：先换一次性票据，再开同源 WebSocket，服务端用 MINA SSHD 开 PTY，xterm 只拿输出；指纹未钉时按钮禁用。终端的开关与时长入审计链，按键不入。**同一行还有「文件」**（`src/screens/AssetFiles.tsx`，`T198`/`T199`/`T200`）：把资产屏切成文件浏览视图（不是第九个菜单），可进目录、看并保存 1 MiB 内的 UTF-8 文本、下载、上传（显式选择是否覆盖）、新建目录、重命名与删除；链接只显示目标、不跟随，超限或非文本的行只有下载。**行上显示属主/属组，并可改三位八进制权限**（`T200`；`000`–`777`，不含 setuid/setgid/sticky，对话框给 `rwx` 预览；链接行没有这个按钮，SFTP v3 的 SETSTAT 会改到目标）。**压缩/解压（`T203`）**：勾选文件或目录后可压成一个 zip（目标必须以 `.zip` 结尾、与选中项同父目录）；归档行（zip/tar.gz/tgz）有「解压」，目标必须是已存在目录。两者都有 64 MiB / 512 MiB / 10,000 条目上限，链接、越界路径与覆盖冲突按控制面的拒绝显示；解压部分失败会明说已写入多少，不假装原子。**编辑器带摘要**：保存时回传打开时读到的 `sha256`，别人先改会拿到 409 `CONFLICT`，本地文本保留并提供「重新读取」。列目录不入链；看文本/下载记 `file.download`，保存/上传/新建目录/重命名/删除/chmod 各记自己的动词（失败也记，但不记内容）。
- **脚本库这一屏**（`src/screens/Scripts.tsx`，`T195`）：租户内保存的脚本按名称列出，展开一行看原样保存的正文、默认参数与创建事实。新建 / 编辑抽屉把名称、说明、正文、类型与默认参数写进 `POST` / `PUT`；**编辑带的是打开抽屉时读到的 `updatedAt`**，别人先写就会拿到 409 `CONFLICT`，而不是静默覆盖。类型是 `SHELL`（正文交给 `sh -c`）或 `ARGV`（一行一个参数、按向量派发，不经过 shell，`T194`）；ARGV 的空行由控制面 400 拒绝。**执行**是同步等待：选机器、按 `NAME=值` 填变量、按 `占位名=资产 id` 指向口令型资产、给 1–600000ms 的超时，结果卡只显示状态、退出码、两个摘要与字节数（契约没有输出正文）。**执行历史**按脚本读 `GET /scripts/{id}/runs`，四态原文显示，`commandId` 可复制——它就是既有中止路由认的句柄；run 行只在派发返回后写入，所以正在跑的那一次还不在表里。**默认参数这一栏本期只随脚本保存，执行不读取它**，界面明写。**外部触发抽屉（M15-4，`T299`，`src/screens/scripts/TriggersDrawer.tsx`）**：行上可开「外部触发」，铸 per-script 公开令牌——目标机器与变量集在创建时冻结，明文令牌只回一次（可复制、不进列表），列表只读回目标与参数并可撤销；公开门 `POST /api/v1/script-triggers/run` 只认令牌，间隔内 429。
- **构建这一屏**（`src/screens/Builds.tsx`，`T235`，`T239` 接入 WebHook 门，`T241` 补齐发布历史）：租户内的 Git/SVN 仓库凭据与构建配置。仓库只列地址与用户名，凭据永不回读；换凭据是删掉再建一行，仍被配置引用的仓库会被 409 拒绝。SVN 行（M13b）填 `svnUrl`/用户名/口令或私钥/`svnTrustAnchor`/`svnDepth`，构建配置对 SVN 只给 `SHELL`，分支是 `HEAD` 或数字 revision，运行历史显示 `sourceRevision`。配置抽屉按类型分两种形状：`SHELL` 要构建命令，`DOCKER` 要 Dockerfile 与镜像 tag；两者都声明产物路径（一行一个）、保留天数、可选定时 cron 与「只在有新提交时构建」。行上可以**构建**（容器配置可勾选构建成功后推送镜像）、看**历史**、编辑、WebHook 装/拆门、删除；有历史的配置删除会被拒绝。**历史抽屉**读 `GET /build-configs/{configId}/runs`（不含转录），行上有「日志」「发布」「停止」；**日志抽屉**用 `after` 游标每 1.5 秒追一次，只在该次运行非终态时轮询，转录被 runner 截断时有一句明说。运行成功时出现**发布产物**：多目标行（受管 agent，不含 runner）、每行一个文件根 id 与根内已存在的目录、是否覆盖、共用可选前后脚本，弹窗记住上次表单并提供最近目标快捷项，提交后轮询批次行显示成功/失败台数、逐目标状态与失败码。**目录必须已存在**（agent 不建目录，前置脚本就是建它的地方），界面在这一格明写。**发布历史抽屉**（`src/screens/builds/ReleaseHistoryDrawer.tsx`，`T241`）列出这次运行的发布批次（父/子状态、成功/失败台数、失败码、可展开的逐目标结果），每行可开**步骤日志**（`after` 游标；共享拉取一行没有目标，其余步骤标到机器与目录）、**复制此次发布**（带入目标与脚本）、**再次发布**、**仅重试失败机器**（只把失败目标发成新批次），以及**回滚到上一个成功版本**——它读配置级发布历史（`GET /build-configs/{configId}/releases`），带入更早成功批次的目标与脚本后走一次普通发布。**M12-4 起**发布在 push 前把目标旧文件捕获到控制面 spool（`REPLACED`/`CREATED`），所以历史抽屉另有**撤销此次发布**：按文件恢复/删除，属主与权限走已有 chmod；捕获不到的旧文件（零字节、路径拒绝）会让该目标在写入前失败，界面不假装能回滚。备份随发布 `retentionDays` 整批清理。
- **租户与成员这一屏**（`src/screens/Organization.tsx`，`T152`）：把后端早已交付、此前没有界面入口的租户 / 成员 / 账号路由接上。租户卡只列**这个账号自己能站的租户**（`displayName` 为 `null` 是引导租户，界面不替它起名），可以切换过去、也可以新建；切换成功后重新读 `/api/v1/session`，因为控制面换了会话 id 且角色按新租户重读，整屏以新租户为 key 重挂重读，不留上一租户的读数。成员卡一次发两个独立读（名册与「曾在这里的人」）并各占一个失败槽：一个 200、一个 403 时两句话都还在，不会互相擦掉。授予 / 撤销角色、停用 / 启用、重置口令都从名册或前成员表里取 id，不让操作员凭记忆填。**准确说**：撤销、停用 / 启用、重置直接取行上的 id；授予的 `userId` 是输入框，可从名册复制、或点前成员表那一行的「填入」预填成 `OBSERVER`，界面不阻止手输。**新建账号**会同时把所选角色授到当前租户，初始口令只在请求里出现。这些写只授给 OWNER，但界面**不按角色隐藏入口**：别的角色读到的是 403 和它的机器码，而不是一个假装不存在的按钮。**同一屏的会话卡（`T206`）**把 `T205` 的两条路由接上：列出当前租户最近 30 分钟有活动的会话（登录名 / 显示名 / 账号 id / 登录于 / 最近活动），逐出先问再动手，`DELETE /api/v1/sessions/{id}` 回 204 后重读。说明段明写逐出在**下一个请求**生效、已打开的长连接不会被关闭；逐出自己时本控制台的下一次请求也会被拒。刷新是手动的，没有后台轮询，新鲜度由每行的「最近活动」表达。**同一屏的租户环境变量卡（M15-5，`T300`，`src/screens/organization/TenantVariablesCard.tsx`）**：表只列名字、类型（密钥/明文）、最后写入时刻与人，**永不回显值**（密钥型没有读路，明文型也因为这一页管的是集合而不是显示）；表单是唯一打值的地方（名字限 `^[A-Za-z_][A-Za-z0-9_]*$`、可勾密钥型走信封），设/删先问再动手，写只授 OWNER；说明段写清合并优先级（租户值 → 运行参数 → 密钥引用）。

前场各屏到此把已交付的**操作员可用**后端能力接完；`/api/v1/audit` 的正向分页与 `/ops/watch` 也已由 `T195` 补片接上。**M12–M15 的批量命令（含批量变量）、发布撤销、常驻服务、agent 文件/标签/升级/概览、脚本外部触发、租户环境变量**也都已接上；仍没有界面入口的主要是机器/runner 这些机器门，以及少数单条读（`GET /assets/{id}` / `GET /scripts/{id}`）。终端由 `T155-b` 交付并在上面一段说明，脚本库由 `T195` 接上。`T119` 把前五屏的句子搬进上面那套目录，`T152` 给第六屏、`T155-a` 给资产屏、`T195` 给脚本屏补了同一套中英文键，而**后端那句 `error` 仍是英文散文加一个机器可读码**。

**结构与守门（2026-11-12 的规范评估修复）**：`src/` 按 `api/ components/ screens/ hooks/ i18n/ test/` 分层，屏幕的子组件放在 `screens/<screen>/`；`App` 用 `lazy` + `Suspense` 按屏加载（xterm 与 antd 的重块因此不再全进首屏），`ErrorBoundary` 在 `main.tsx` 兜住渲染异常。所有分页列表（机器 / 资产 / 脚本 / 租户 / 成员 / 邀请 / 会话 / 构建配置 / 构建运行 / 发布批次 / 仓库 / 注册中心 / 脚本历史 / 传输）回答 `{records, total, size, current, pages}`，由共享的 `PageBar` 翻页；`total` 是同一谓词的精确计数，不是本页条数。`pnpm test:coverage` 现在带 V8 覆盖率下限（当前基线 **72.24% 行覆盖**，阈值 lines 65 / functions 65 / branches 58 / statements 65，2026-12-07 连同 AI 屏测试一起量），`UiContractFreshnessTest` 生成的 `API_RECORD_FIELDS` 在编译期与手写类型对账、在运行期检查关键字段（开发环境抛错，生产记日志后继续渲染）。

**证据的形状**：`T112` 那一遍是登录链路的六屏，`T113` 加了五屏（08–12），`T114` 又加六屏（13–18），`T115` 再加六屏（19–24），`T116` 再加五屏（25–29），都由 Chrome 经 CDP 驱动，而且跑的是**一个真控制面 + 一个真 agent**（都从 `next-dist` 的包里起进程，心跳配成 3000ms，好让"运行中镜像"在一屏之内看得见变化）。链上读到 `agent.register` → `command.abort outcome=SENT` → `command.dispatch … exit=null`，其中那句中止原因是操作员在浏览器里填的。**`T114` 这一遍另外做了两件事，都不是装饰**：推满 **200 次真传输**，因为台账窗口是每机 200 行，不填满就永远读不到 `complete=false` 那个形状；以及**建一个 OBSERVER 账号并真的以它登录**——运维摘要要的 `READ_MEMBERSHIP` 只有 OWNER 有，而审计链的 `READ_AUDIT` OBSERVER 有，所以这一屏天然同时出现"被拒的一格"与"答上来的一格"，没有伪造任何一次回答（403 是控制面自己回的）。

**渲染那一遍替操作员提了十一次醒**（这些都是代码读起来对、页面上不对的东西）：

- 页眉那句副标题在深色页眉上用的是深色墨，亮色主题下几乎看不见（`T112`）。
- 技术原因被拼进操作员那句话里，于是 `Failure` 有了 `message` 与 `detail` 两行（`T112`）。
- 请求根本没送达时没有状态码可分支，所以每个请求过同一个 `call()`，没应答归 `unreachable`；而被拒绝的登出（403）原先被显示成已退出（`T112`）。
- 派发还挂着的时候，中止按钮点不动——它和派发表单共用一个 busy 标志，antd 的 loading 按钮吞掉点击，而这正是中止功能存在的场景（`T113`）。
- 503 被归成 `unreachable`：503 说的是那台机器现在没有活动会话，`unreachable` 说的是控制面根本没应答，两件事在界面上曾经同一个形状（`T113`，现在是 `kind: 'agent'`）。
- 失败条渲染在长页面之上、视线之外，操作员看不见自己刚触发的错误——现在 `FailureAlert` 把页面滚回顶部，断言读的是元素是否真在视口里（`T113`）。
- **同一屏两格共用一个失败槽，答上来那一格把被拒那一格的话擦掉了**：被拒那句话连出现都没有出现（两次写在同一个 React 批次里合成一次渲染，DOM 一次都没变），操作员只剩"还没有读数"而不知道为什么。现在**一次读取一个槽**，槽的名字就是那次读取的名字（`T114`，`src/components/FailureAlert` 里那个 `Reporter`）。
- **审计表里一个 UUID 在窄列上换了五行**，于是每一行都成了一段落，而当时所有断言全绿。现在单元格一律单行、由浏览器裁剪，断言数的是行盒（`T114`）。
- **表比界面宽之后哈希列掉在滚动区外面**，而界面上没有看得见的滚动条——找不到的一列等于没有这一列。哈希列因此钉在右侧，断言读的是它的矩形是否真在视口里（`T114`）。
- **再铸一个纳管码会把屏上那串悄悄换掉**，而被换掉的那串在过期前仍然有效：操作员会以为眼前这串是唯一的活码。现在屏上明说这件事，断言读的是第二次铸之后第一串不在 DOM 里、且那句话说在（`T115`）。
- **传输台账比界面宽，"取消"那颗按钮被滚动容器裁在视口外**——而 `getBoundingClientRect` 仍报它在窗口内，第一版判据因此放过了未钉住的变异。操作列钉右之后，判据改成"在裁剪它的容器矩形内"，这才量的是"看得见"（`T116`）。


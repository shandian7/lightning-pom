# 操作员 API 契约（前端进场用的那一份）
> English rendering: `docs/API.en.md`. 两份写的是同一份契约；路由与错误码以代码为准，任何一边落后都以控制面的路由走查与 `UiContractFreshnessTest` 为准。

**这份文件是什么**：把控制面对操作员暴露的每一个 HTTP 入口的形状一次写全，让前端不必读 Java 就能开工，也不必靠对话猜。**每一条都是当场从代码里读出来的**（拆分为 8 个服务后，控制器分散在各自的 `*.controlplane.controller` 包下：接入网关 8 个、身份与访问 20 个、资产运维 22 个、流水线构建 37 个、AI 知识 5 个、可观测 6 个、系统配置 8 个、审计服务 1 个，共 107 个 `@RestController` 与 15 个 `@RestControllerAdvice`（如 `ApiExceptionHandler`）。机器那几条门的路由也列在下面，再加上 Spring Security 注册的那条登出），不是设计意图的复述。**它没有新的守手**：路由集合由 `next-archtests` 的契约基线管着（当前 358 条）（改一条路由不改那份名单，构建会红），这份文件本身是给人读的，所以它会漂——漂的第一信号是那条走查红没红。

**它不管什么**：Agent 的 WebSocket 机器协议、内部实现细节和监控采集链路；这些由协议测试、架构门禁和代码负责。


---

## 会话、CSRF 与跨源

| 事项 | 现在的形状 | 前端要知道的 |
|---|---|---|
| 会话载体 | 容器 session cookie（`HttpSessionSecurityContextRepository`） | 所有请求必须带 cookie（`credentials: 'include'` 或同源） |
| cookie 属性 | `SameSite=lax`，写在各服务 `src/main/resources/application.yml` 的 `server.servlet.session.cookie` 那一处 | 注释里明写前提：**UI 由服务端自己 serve**。将来换源这条要重新判 |
| CSRF | Spring Security 默认：token 在 session 里，请求用 `X-CSRF-TOKEN` 头或 `_csrf` 参数 | `GET /api/v1/csrf` 就是把这把钥匙交到客户端手上的那一步：**任何写操作前先取一次，登录也算写操作**（2026-11-07：不带 token 的 `POST /api/v1/login` 回 **403**）。它回 `{"token","headerName","parameterName"}`，用 `headerName` 那个名字发。**所以第一次进场的顺序是固定的**：先 `GET /api/v1/csrf`（带 cookie jar），再 `POST /api/v1/login` |
| 跨源 | **没有 CORS 配置**（后端主源码扫过 `CorsConfiguration`/`CorsRegistry`/`CrossOrigin`/`allowedOrigins`：0 命中；产物 HTML 上的 `crossorigin` 是资源属性，不是跨源策略），cookie-based SPA 那套 CSRF 配方试过并被拒（拿不到 `Set-Cookie`，理由写在 `SecurityConfiguration` 的注释里） | 现阶段必须**同源部署**。要跨源，先做后端那一颗决定并补一条测试，不是前端自己配代理 |
| 登出 | `POST /api/v1/logout`，由 Spring Security 直接注册 | **它不在控制器路由名单里**，所以从控制器数路由数不到它——别因此以为没有登出 |
| 租户 | 登录后 `POST /api/v1/tenants/select` 选当前租户，会话带租户 | 所有读写的租户都取自会话，**请求体里没有 tenant 这一项**（除了登录那一次） |

**已交付**：OIDC、邀请制与密码变更/管理员重置口令时的逐出、MFA/TOTP。**仍未交付**："记住我"、token 刷新、邮件发送（邀请链接由发起人自己复制转达）。**MFA/TOTP 默认关闭**：只有账号主动登记并确认验证器后，登录才要求六位码；OWNER/OPERATOR 也不会被角色强制登记。部署若显式设置 `LIGHTNINGPOM_MFA_ENFORCE_REQUIRED_ROLES=true` 才恢复角色强制策略。启用或登录已启用账号需要 `LIGHTNINGPOM_MFA_KEY`（32 字节 Base64），未配置时回 503 `MFA_UNAVAILABLE`——这是失败关闭，不是"当作没登记"。

---

## 错误契约

错误体是**两个字段**：`{"error": "给人看的一句话", "code": "机器用来分支的稳定标识"}`。

**语义仍然全在 HTTP 状态码上**，`code` 不是第三条语义，也不是翻译钩子：它由那个决定状态码的 handler 一起给出，所以它不会与身边那句话互相矛盾。`error` 那句话**保持英文并且不随语言变**——一句话可能同时容纳两种原因（例如登录失败那句不区分名字、口令还是成员关系），而界面要分支的东西已经有地方待着了。前端**不解析文本**；按 `code` 选自己要显示的那句话是这条字段铺好的路：界面按 `code` 选话，状态码退成"回答里根本没有 `code`"时的那一层。

`code` 的取值：安全链给 `NOT_SIGNED_IN` / `CSRF_REQUIRED` / `FORBIDDEN`，租户停用时的请求拦截（恢复路由之外）给 `TENANT_SUSPENDED`，改口令守卫（`PasswordRotationGuard`，一个 MVC 拦截器）给 `PASSWORD_CHANGE_REQUIRED`，MFA 登记守卫（`MfaEnrollmentGuard`）给 `MFA_ENROLLMENT_REQUIRED`；advice 给 `CREDENTIALS`、`NAME_TAKEN`、`ENROLLMENT_CODE_REJECTED`、`WRONG_PASSWORD`、`FORBIDDEN`、`AGENT_UNREACHABLE`、`TENANT_EXISTS`、`UPLOAD_TOO_LARGE`、`INVALID_REQUEST`、`WRONG_METHOD`、`WRONG_CONTENT_TYPE`、`MISSING_PARAMETER`、`MISSING_PART`、`MALFORMED_PARAMETER`、`UNREADABLE_BODY`、`UNKNOWN_PATH`、`ASSET_UNREACHABLE`、`SSH_AUTH_FAILED`、`HOST_KEY_CHANGED`、`HOST_KEY_UNPINNED`、`TERMINAL_LIMIT`、`CONFLICT`、`NOT_FOUND`、`PARTIAL_OPERATION`、`MFA_REQUIRED`、`MFA_INVALID`、`MFA_REPLAYED`、`MFA_UNAVAILABLE`、`MFA_ALREADY_ENROLLED`、`MFA_NOT_ENROLLED`、`MFA_NOT_PENDING`、`MFA_THROTTLED`、`SSO_UNAVAILABLE`（OIDC 声明状态码的机器可读版：503/502/504 上游不可达）、`OIDC_UNAVAILABLE`（advice 另一条 OIDC 不可用回答）；OIDC 受限会话守卫（`OidcMfaGuard`）给 `MFA_VERIFICATION_REQUIRED`；Docker 面给 `DOCKER_NOT_SUPPORTED`、`DOCKER_FAILED`、`DOCKER_TIMEOUT`、`DOCKER_SESSION_GONE`、`EXEC_LIMIT`；Swarm 面给 `SWARM_UNAVAILABLE`（这台机器答不出集群：不是 manager、没加入 Swarm 或引擎不可达）、`SWARM_REJECTED`（引擎明确拒绝了这个问题）；资产文件面给 `FILE_MANAGER_BUSY`；构建面给 `BUILD_CONFIG_IN_USE`、`BUILD_RUNNER_NO_RUNNER`、`BUILD_RUNNER_AMBIGUOUS`、`BUILD_RUNNER_OFFLINE`、`BUILD_RUNNER_UNKNOWN`、`BUILD_RELEASE_NOT_SUCCEEDED`、`BUILD_RELEASE_ALREADY_RUNNING`、`BUILD_RELEASE_NOT_FOUND`、`BUILD_RELEASE_STILL_RUNNING`、`BUILD_ROLLBACK_UNKNOWN_TARGET`、`BUILD_ROLLBACK_CONFIRM_MISMATCH`、`BUILD_ROLLBACK_ALREADY_RUNNING`、`BUILD_ROLLBACK_BACKUP_EXPIRED`、`BUILD_ROLLBACK_NOTHING_TO_DO`、`NOT_DISPATCHABLE`；邀请制给 `INVITATION_INVALID`；平台内部失败给 `INTERNAL_ERROR`；机器自己拒绝的两条（中止被拒、传输被拒）**直接用协议里那个 `ErrorCode` 名**（`NOT_SUPPORTED`、`TOO_LARGE`、`NO_SUCH_FILE`、`CANCELLED`……），不再另起一个本地标签，避免把协议里已有的区分扁平化丢掉。

**两件事要说清**：①这句话**保持英文**，而界面有中文与英文两种读法——界面按契约原样显示它、只在下面另起一行写自己那句，所以操作员看到的仍是混排。边界是：`error` 不随语言变，`code` 提供机器可读分支，散文不翻译。**同一格里还有一句按现状写的**：其中一种码界还不止换句子——收到 `PASSWORD_CHANGE_REQUIRED` 它把操作员带到唯一那条不会被拒的路（改口令那一屏），拒绝的那句话跟着过去；`FORBIDDEN` 与 `CSRF_REQUIRED` 这类**不许移动**任何人。界面给操作员那句仍**按 `code` 选**，所以一个状态码在屏上可以有几种说法——403 的四种（`FORBIDDEN`、`WRONG_PASSWORD`、`PASSWORD_CHANGE_REQUIRED`、`CSRF_REQUIRED`）是四句不同的话，而**没有 `code` 的回答**（真容器里那份 Boot 默认体就是这个形状）退到按状态码那一句。契约这边一个字没动：`code` 仍然不是第三条语义，只是界面自己选话的把手。②这一节管的是**控制面答了**的情况；连不上、端口没人监听时 `fetch` 直接 reject，那一刻没有状态码也没有体，那是界面自己的一类回答（`ui/src/api/api.ts` 里的 `unreachable`），不是契约里的某个状态码。

**有一条界**：安全链自己给出的两条回答与控制器/advice 这条路形状不同——不带 CSRF 头的登录回 Boot 默认体 `{"timestamp","status","error","path"}`，未登录一侧走 `HttpStatusEntryPoint`，状态码 401 而体为空。这两条统一为 `{"error": …}`，理由只有一条：**登录是界面的第一个请求**。CSRF 那一条的 `error` 里直接点出 `GET /api/v1/csrf`，因为**登录本身也算一次写**。未知 `/api/` 路径的 404 也收进同一形状：`ApiExceptionHandler` 处理静态资源与 handler 都找不到的那两个异常，回 404 + `{"error":"no such API route","code":"UNKNOWN_PATH"}`；SPA 回落对 `/api/` 仍然返回空，不会把页面塞给 API 客户端。界面按 `code` 选话、没有 `code` 才退回状态码，解析文本这条路仍然不许走。**2026-11-10 真容器读数**：standalone exec jar 起 Tomcat 11.0.27 于 18094，已登录未知 `/api/` 路径回 404 + `UNKNOWN_PATH`，未登录回 401 + `NOT_SIGNED_IN`。

| 状态 | 什么时候 | 出处 |
|---|---|---|
| 400 | 请求本身不对（参数、body 形状、这个舰队做不到的请求）；也是所有没点名的协议码的落点 | 非法参数、`INVALID_REQUEST`、`NOT_SUPPORTED`、`UNAUTHORIZED`/`UNSUPPORTED_PROTOCOL_VERSION`（这两条本是平台对机器说的，不该出现在操作员这一侧） |
| 401 | 没登录 / 登录口令不对 / 纳管码不被接受 | |
| 403 | 已登录但这个角色不能做这件事，**话里点着那个动作名**（例如 `ABORT_COMMAND is missing ...`） | |
| 404 | 协议码 `NOT_FOUND`；未知 `/api/` 路径给 `UNKNOWN_PATH`；另一个租户或不存在资产 id 也给 `NOT_FOUND` | |
| 409 | 状态冲突：`CONFLICT`、`CANCELLED`（被取消过的传输再要一次同 id 的推送）、`HOST_KEY_CHANGED`（钉住的主机指纹与本次不一致，凭据没有送出去）、`HOST_KEY_UNPINNED`（资产还没钉住主机指纹，要先探测一次）、`NAME_TAKEN`（机器名/登录名/资产名重名，或机器已纳管）、`TENANT_EXISTS`（租户 id 已注册） | |
| 405 | 路由在、方法不对（`WRONG_METHOD`，话里给出这条路收哪些方法） | |
| 415 | Content-Type 不是这条路读的（`WRONG_CONTENT_TYPE`） | |
| 413 | 超出单文件上限（`TOO_LARGE`） | |
| 429 | 限速（`RATE_LIMITED`）；终端限额不足给 `TERMINAL_LIMIT` | |
| 500 | 平台自己在操作中途失败：解压已经写入一部分文件后失败（`PARTIAL_OPERATION`，消息里带已完成文件数）；已写入的远端文件无法回滚，重试同一请求不自动安全 | |
| 502 | 上游机器给了一个不能用的回答：协议码 `INTERNAL`，以及**结果丢了**（`CommandResultLostException`）——注意它**不是** 504；资产方向另有 `ASSET_UNREACHABLE`（地址/端口不通）与 `SSH_AUTH_FAILED`（资产拒绝凭据） | |
| 503 | 那台机器现在没有活会话 | **这是机器的沉默，不是平台的沉默**：界面把它归成 `agent` 一档，与"请求根本没送达"（`unreachable`，那一刻还没有状态码）分开显示 |
| 504 | 命令超时：机器还活着也可能还在跑，**结果未知**，重试由调用方决定 | |

`AgentSessionHandler` 那侧的拒绝（协议码 `UNAUTHORIZED` 等）是给机器的，不经过这条 advice——这一句的意义是：前端不要把 401 当成"平台坏了"。

---

## 路由目录

以下 358 条是控制器上的全部入口，加上面那条登出。

### 会话与账号
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/login` | `{"loginName","password","tenant"?,"code"?}` | `OperatorView`，或 401 `MFA_REQUIRED` | `tenant` 可省；口令是 `char[]`，服务端用完就洗；**这一条也要 CSRF 头**（见上面会话那一表与错误契约那一节的界），第一次进场还没有会话与 token，所以顺序是 `GET /api/v1/csrf` → `POST /api/v1/login`。**已登记 MFA 的账号**第一次不带 `code` 会拿到 401 `MFA_REQUIRED`（不建会话），浏览器带同一份凭据与六位码重提；码错 `MFA_INVALID`，同一个码用了两次 `MFA_REPLAYED` |
| `GET /api/v1/login/tenants` | — | `{tenants:[{tenant,displayName,standalone}]}` | 公开；固定第一条是本部署自己的保留租户（`00000000-0000-0000-0000-000000000001`，`standalone:true`，`displayName` 为空——名字由客户端按当前语言渲染），其余为 `lightningpom.login.tenants` 配置中状态 `ACTIVE` 且 `visibility` 不为 `HIDDEN` 的租户；不返回账号成员关系。登录页直接用它组成只选下拉框（本标签页上次使用的租户仅作预选，不再是选项）。标了 `HIDDEN` 的租户不在这个目录里，但凭 id 仍可登录：`/api/v1/login` 的 `tenant` 传其 UUID 即可，也可以从带 `?tenant=<uuid>` 的链接直达（该参数只做预选，准入仍由登录时的成员校验决定） |
| `GET /api/v1/session` | — | `OperatorView = {id, tenant, roles[], passwordChangeRequired, mfaEnrolled, mfaEnrollmentRequired, mfaVerifyRequired}` | 前端用它判断"我是谁、在哪个租户、能不能进"；`mfaEnrollmentRequired=true` 时会话存在但只能走登记路由；`mfaVerifyRequired=true` 是 OIDC 已认证但还欠一次六位码，只能走验证路由 |
| `GET /api/v1/oidc/status` | — | `{enabled, displayName}` | 公开；登录卡据此决定是否画「使用企业登录」按钮 |
| `GET /api/v1/oidc/authorize` | — | 302 到 IdP | 公开；生成并保存 state/nonce/PKCE（S256），disabled 时 404 |
| `GET /api/v1/oidc/callback` | `?code&state` | 302 `/`、`/?oidc=mfa` 或 `/?oidc=bound` | 公开；失败统一 302 `/?oidc=failed`，不透露账号是否存在。已登记 MFA 的账号进入受限会话，`OperatorView.mfaVerifyRequired=true`。**登录与绑定共用这一条回调**：会话里带绑定标记时走绑定半程，成功 302 `/?oidc=bound`；标记与当前登录账号不是同一人（中途换号/登出）什么都不写 |
| `POST /api/v1/me/oidc-bind` | — | `{redirectUrl}` | 把外部身份绑到**当前会话的账号**——特权账号（OWNER/OPERATOR）唯一的绑定门，自动匹配只绑非特权。要 CSRF；未登录 401，未配置 404，IdP 不可达 503。浏览器随后导航到 `redirectUrl`，回调写 `identity.oidc.bind`（detail 带 `via=explicit`）；同一 subject 已绑在本账号是幂等成功，绑在别人账号上回调拒（302 `/?oidc=failed`） |
| `POST /api/v1/session/mfa/verify` | `{code}` | 204 | OIDC 会话的第二步；无 pending 409 `MFA_NOT_PENDING`，错码 401 `MFA_INVALID`，重放 401 `MFA_REPLAYED`，同源失败过多 429 `MFA_THROTTLED`。通过后 `/session` 的 `mfaVerifyRequired` 变回 `false` |
| `POST /api/v1/session/password` | `{"current","newPassword"}` | 204 | `passwordChangeRequired=true` 时**豁免名单之外的工作路由都是 403**；名单是 `session`、`session/password`、`session/mfa/verify`、`csrf`、`login`、`logout`、`me/events`、`me/permissions`、`actuator/health` 与机器那三条（agent 登记、agent 会话、MCP；`PasswordRotationGuard.EXEMPT`，共 12 条）。同一事务里结束该账号在**其他所有租户**的会话，发起这次修改的浏览器保留 |
| `GET /api/v1/session/mfa` | — | `{enrolled, pending, required}` | 读调用者自己的登记状态；`pending` 是"生成了密钥但还没确认码" |
| `POST /api/v1/session/mfa/enroll` | — | `{secret, otpauthUri}` | 生成/替换 pending 密钥；明文只在这条回答里出现一次。已确认登记回 409 `MFA_ALREADY_ENROLLED` |
| `POST /api/v1/session/mfa/activate` | `{code}` | 204 | 确认六位码后登记生效，写 `identity.mfa.enroll`；其他会话结束，当前会话保留。登记被并发替换时 409 `MFA_ENROLLMENT_SUPERSEDED`；错码过多 429 `MFA_THROTTLED` |
| `POST /api/v1/session/mfa/disable` | `{code}` | 204 | 默认策略下任何已启用账号都可用当前码关闭；写 `identity.mfa.disable`。只有显式开启 `LIGHTNINGPOM_MFA_ENFORCE_REQUIRED_ROLES=true` 时，OWNER/OPERATOR 才回 403 `FORBIDDEN`。登记被并发替换时 409 `MFA_ENROLLMENT_SUPERSEDED`；错码过多 429 `MFA_THROTTLED` |
| `POST /api/v1/users/mfa/reset` | `{userId}` | 204 | 只给 OWNER（`RESET_MEMBER_MFA`）；清掉目标登记、结束其所有会话、写 `identity.mfa.reset`；目标必须在本租户，且不能是自己 |
| `GET /api/v1/sessions` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id, userId, loginName, displayName, createdAtEpochMillis, lastSeenAtEpochMillis}], total, size, current, pages}` | 只给 OWNER；只列当前租户、最近 30 分钟有活动的会话。`id` 是逐出路由要的公开 id，**不是**令牌或其摘要 |
| `DELETE /api/v1/sessions/{sessionId}` | — | 204 | 只给 OWNER；按公开 id + 当前租户结束一条会话，下一请求 401。不存在或不属于本租户都回 400，不确认存在性 |
| `GET /api/v1/csrf` | — | `{token, headerName, parameterName}` | 写操作前取 |
| `POST /api/v1/logout` | — | **204，没有 JSON 体**（此前是 302） | 由 Spring Security 处理，所以不在控制器路由名单里；改成 204 是同源 SPA 不需要服务端页面重定向的契约决定，界面也**不按 2xx 解析这条的响应体**（本来就没有体）。**反过来也一样：这一条被拒（403，CSRF 没配上）时并没有退出**，界面因此留在已登录那一屏并把那句话显示出来 |
| `POST /api/v1/users` | `{loginName, displayName, password, roles[]}` | 201 + `CreatedUser = {id, loginName, displayName, roles[]}` | |
| `POST /api/v1/users/password/reset` | `{userId, password}` | 204 | 把目标账号置为"必须改口令"，并在同一事务里结束它在**所有租户**的会话：凭据是全局的，旧浏览器不能继续充当这个账号 |
| `POST /api/v1/users/disable` | `{userId}` | 204 | 停用账号；结束其在所有租户的会话 |
| `POST /api/v1/users/enable` | `{userId}` | 204 | 恢复账号 |
| `POST /api/v1/users/oidc/unbind` | `{userId, issuer}` | 204 | 只给 OWNER（`MANAGE_IDENTITIES`）；目标必须在本租户名册，否则 400 不确认存在性。删掉该账号在这个 issuer 下的绑定并**结束它在所有租户的会话**（错绑也是一条能用的登录路径），本地口令不动；写 `identity.oidc.unbind`（detail 带 issuer 与结束会话数）。该账号在此 issuer 下没有绑定回 400 |

### 租户与成员
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/tenants` | `?current=1&size=20&q=`（1 基；`size` 默认 20、上限 200；`q` 是按租户显示名的大小写不敏感模糊过滤，分页与 total 都按过滤后计；留空即不过滤） | `{records:[{tenant, displayName, roles[], current, status}], total, size, current, pages}` | 没有显示名的租户 `displayName` 是 `null`（引导租户就是这样）；`status` 为 `ACTIVE` 或 `SUSPENDED`。左栏切换器在输入时用 `q` 走服务端检索，超过一页的成员也能切到 |
| `POST /api/v1/tenants` | `{displayName}` | `TenantView = {tenant, roles[], current}` | 同名冲突 409 `NAME_TAKEN`；名称按 trim 后精确匹配且大小写敏感；**建租户不移动当前会话**（回 `current=false`） |
| `POST /api/v1/tenants/select` | `{tenant}` | `TenantView` | 切换当前租户，**换 session id 并重读角色**；只允许进入 `ACTIVE` 租户。当前租户被停用后，`session`、`csrf`、租户列表、切换与登出仍可用于原地恢复，其他请求回 403 `TENANT_SUSPENDED`；停用的同一动作会结束该租户的终端 WebSocket、agent 指令连接与全部操作员会话（见 `SetTenantStatusUseCase`） |
| `GET /api/v1/tenants/self-serve` | — | `{enabled,maxCount,tenantCount,blocked}` | 自助建租户的门面状态：开关关或达上限时 `blocked=true`，左栏据此禁用“新建”入口而不是提交后才拒。仅 `/api/v1/tenants`（自助路径）受开关与上限约束；平台通道 `/api/v1/platform/tenants` 不受限 |
| `GET /api/v1/tenants/members` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id, loginName, displayName, roles[], status, passwordChangeRequired}], total, size, current, pages}` | 只看当前租户 |
| `GET /api/v1/platform/admins` | — | `[{userId}]` | 平台管理员名单；调用者必须是平台管理员，且不是租户 OWNER 的替代。 |
| `POST /api/v1/platform/admins` | `{userId}` | 204 | 授予平台管理员；未知账号 404，已存在 409 `PLATFORM_ADMIN_ALREADY_EXISTS`。审计 `platform.admin.grant`。 |
| `DELETE /api/v1/platform/admins/{userId}` | — | 204 | 撤销平台管理员；不是管理员 404，最后一个 409 `LAST_PLATFORM_ADMIN`。审计 `platform.admin.revoke`。 |
| `GET /api/v1/menus` | — | `[{code,kind,parentCode,route,titleKey,actionCode,orderNo}]` | 页面/按钮目录；PAGE 有 route，BUTTON 有 actionCode。授 `READ_MEMBERSHIP`；角色写用这里的 code 绑定可见性。 |
| `GET /api/v1/platform/tenants` | — | `[{tenantId,displayName,status}]` | 平台租户元数据；调用者必须是平台管理员，不返回租户业务行。 |
| `POST /api/v1/platform/tenants` | `{displayName,ownerUserId}` | 201 `TenantView` | 创建租户并把 `ownerUserId` 设为该租户 OWNER；平台管理员不自动加入；同名冲突 409 `NAME_TAKEN`，大小写语义同上。 |
| `PUT /api/v1/platform/tenants/{tenantId}/status` | `{status: ACTIVE 或 SUSPENDED}` | 204 | 停用/恢复租户；停用后登录与存量请求均拒绝。审计 `platform.tenant.status`。 |
| `GET /api/v1/platform/credentials/keyring` | — | `{activeVersion, versions:[{version,asset,dockerRegistry,gitRepository,buildHook,alertChannel,tenantVariable,total}]}` | 平台密钥环只读面：active 版本、环里每个版本（已无行引用的也列出，计数 0）与库里出现而环里没有的版本，各带六类行数（`tenantVariable` 只算**密钥型**变量，明文变量没有信封）；平台管理员。 |
| `POST /api/v1/platform/credentials/keyring/rotate` | `{confirm:true, expectedVersion:N}` | `{activeVersion, reSealed, versions}` | 平台管理员；单事务把 asset/docker_registry/git_repository/build_hook/alert_channel/tenant_variable **六类**表的密文行全部 re-seal 到 active 版本（含密钥型租户变量；明文变量与 MFA 密钥没有信封，不纳入）；active 必须比最新引用版本正好 +1；审计 `credential.rotate`。 |
| `GET /api/v1/roles` | — | `[{id,slug,nameKey,builtin,version,actions[],menus[],scopes{type:{kind,ids[]}}}]` | 读本租户的角色配置，授到 `READ_MEMBERSHIP`（今天 OWNER）。`menus` 同时含 PAGE 与 BUTTON 码；`scopes` 是角色原始范围，未合并。 |
| `POST /api/v1/roles` | `{slug,nameKey,actions[],menus[],scopes[{resourceType,kind,ids[]}]}` | 201 + RoleView | 创建角色；slug 小写 1–64，动作/菜单/范围都必须是操作者子集（防提权），失败 400 `ROLE_ESCALATION`/`INVALID_ACTION`/`INVALID_MENU`/`BUTTON_WITHOUT_ACTION`/`CUSTOM_SCOPE_*` 等；CUSTOM id 必须是本租户可寻址行（AGENT/ASSET/SCRIPT/BUILD_CONFIG/DOCKER_REGISTRY/GIT_REPOSITORY/MEMBERSHIP/USER_IDENTITY），否则 400 `CUSTOM_SCOPE_FOREIGN_ID`，slug 重复 409 `ROLE_SLUG_TAKEN`。授 `MANAGE_MEMBERSHIP`，审计 `rbac.role.create`。 |
| `PUT /api/v1/roles/{roleId}` | 同 POST 去掉 slug，加 `expectedVersion` | 200 + RoleView | 整角色替换；版本落后 409 `ROLE_VERSION_CONFLICT`；内置可改但不可删。审计 `rbac.role.update`，成员会话被逐出。 |
| `DELETE /api/v1/roles/{roleId}` | — | 204 | 删非内置角色；内置 409 `ROLE_BUILTIN_IMMUTABLE`；会让租户失去全量角色 409 `LAST_FULL_ROLE`。审计 `rbac.role.delete`。 |
| `GET /api/v1/members/{userId}/roles` | — | `{roleIds:[...]}` | 读取成员当前角色 id 集合，成员卡据此回显；授 `READ_MEMBERSHIP`。 |
| `PUT /api/v1/members/{userId}/roles` | `{roles:[roleId...]}` | 204 | 整组成员角色替换；目标角色必须防提权子集；至少保留一名持有全量角色的成员，否则 409 `LAST_FULL_ROLE`。审计 `rbac.member.roles`。 |
| `GET /api/v1/tenants/members/former` | — | `{members[], complete, eventsRead}` | 从审计链重建的"曾在这里的人"；`complete` 说这段读全没有 |
| `POST /api/v1/tenants/members` | `{userId 或 loginName, roles[]}`（恰好一个） | 204 | `loginName` 是给"本租户从未见过的既有账号"用的：它的 id 在本租户的任何读面上都不存在，而重名建号会被 409 拒。代价明写：OWNER 可以用它问出"这个登录名在平台上存在吗"（成功即确认），应答不透露对方所属的租户 |
| `POST /api/v1/tenants/members/revoke` | `{userId, roles[]}` | 204 | 两个拒绝都是 400 而不是 403：要撤的角色一个都不在它身上、或这是租户最后一个 OWNER |

### 邀请
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/invitations` | `{loginName, displayName?, roles[], ttlHours?}` | 201 + `Created = {id, code, expiresAtEpochMillis}` | 只给 OWNER（`PROVISION_USER`）；`ttlHours` 默认 72，范围 1–168；**`code` 只在这条回答里出现一次**，库里只存 SHA-256 摘要。登录名已有账号回 409 `NAME_TAKEN`，并提示改用「授予角色」 |
| `GET /api/v1/invitations` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id, loginName, displayName, roles[], createdBy, createdAtEpochMillis, expiresAtEpochMillis, expired}], total, size, current, pages}` | 只给 OWNER（`MANAGE_INVITATIONS`）；只列当前租户未接受、未撤销的邀请（含已过期并标记）。不含摘要或串 |
| `DELETE /api/v1/invitations/{invitationId}` | — | 204 | 只给 OWNER；已撤销再撤销是 204（幂等），已接受回 400。不存在或别的租户的 id 都回 400，不确认存在性 |
| `POST /api/v1/invitations/accept` | `{code, password}` | 201 + `OperatorView` | **公开**（与登录同级，CSRF 仍要）；一次性，不接受客户端传租户、登录名或角色。成功即建号 + 成员关系 + 会话。未知/过期/已接受/已撤销/租户已停用统一 400 `INVITATION_INVALID`；口令太短 400 `INVALID_REQUEST`；登录名已被占用 409 `NAME_TAKEN` |

### 机器（Agent）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/agents` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id, name, publicKeyFingerprint, agentVersion, enrolledAtEpochMillis, lastSeenAtEpochMillis, revokedAtEpochMillis, versionMatches}], total, size, current, pages}` | 只有当前租户的；`agentVersion` 在每次认证时按 HELLO 回写；`versionMatches=false` 只在部署配置 `lightningpom.agent.expected-version` 非空且不一致时出现 |
| `DELETE /api/v1/agents/{agentId}` | — | `AgentView`（带 `revokedAtEpochMillis`） | 撤销不是删除：行还在，`revokedAtEpochMillis` 有值；当前活跃及待认证连接都会关闭，cluster 通过共享 outbox 保证跨实例断连 |
| `GET /api/v1/agents/{agentId}/upgrade/target` | — | `{version, packageName}` | 通道最新 agent release 的目标版本，给面板显示「当前→目标」；权限同 `REVOKE_AGENT` |
| `POST /api/v1/agents/{agentId}/upgrade/precheck` | — | `UpgradeView` | 目标版本取发布通道最新 agent release；校验签名/摘要/版本并写一条 PRECHECKED；授到 `REVOKE_AGENT` |
| `POST /api/v1/agents/{agentId}/upgrade` | `{upgradeId}` | 202 `UpgradeView` | 驱动 offer→push→apply；失败把记录标 FAILED；授到 `REVOKE_AGENT` |
| `GET /api/v1/agents/{agentId}/upgrades` | `?limit=30` | `[UpgradeView]` | 单机升级历史；`READ_AGENTS` |
| `GET /api/v1/ops/upgrades` | `?agentId=&limit=50` | `[UpgradeView]` | 平台管理员跨租户最近升级；`agentId` 把视野收窄到一台机器，不论它在哪个租户；每租户 scoped 读、合并后按创建时间倒序 |
| `GET /api/v1/ops/upgrades/page` | `?agentId=&current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[UpgradeView], total, size, current, pages}` | 同一读面的分页形态；平台管理员 |
| `GET /api/v1/ops/agents` | — | `[{id,name,agentVersion,lastSeenAtEpochMillis}]` | 系统页选机器：平台管理员跨租户 fleet；不含公钥；只列前 200 台，其余走分页面 |
| `GET /api/v1/ops/agents/page` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id,name,agentVersion,lastSeenAtEpochMillis}], total, size, current, pages}` | 同一选机器读面的稳定分页（按名称排序）；平台管理员 |
| `GET /api/v1/agent-labels` | — | `[{agentId, key, value, updatedAtEpochMillis}]` | 当前租户全部机器标签，供机器列表筛选。读 `READ_AGENTS` |
| `GET /api/v1/agents/{agentId}/labels` | — | 同上 | 单机标签；agent 不属于本租户 404。读 `READ_AGENTS` |
| `PUT /api/v1/agents/{agentId}/labels/{key}` | `{value}` | `{agentId, key, value, updatedAtEpochMillis}` | 写入/覆盖一个标签；key 1–64（字母数字点横线）、value ≤256。写 `MANAGE_AGENT_LABELS`（OWNER+OPERATOR） |
| `DELETE /api/v1/agents/{agentId}/labels/{key}` | — | 204 | 幂等删除；写 `MANAGE_AGENT_LABELS` |
| `GET /api/v1/agents/{agentId}/metrics/history` | `?from=&to=&step=raw`（`step` 也可为 `5m`） | `{agentId, step, fromEpochMillis, toEpochMillis, points:[{atEpochMillis, metrics:[{metric, avg, max, min, sampleCount}]}]}` | 单机资源历史。`from`/`to` 是 epoch 毫秒、两端包含；`step` 缺省 `5m`，`raw` 是 30 秒原始点（最多最近 24h），`5m` 是 5 分钟桶（最多最近 7d）。窗口超过 7 天、raw 超过 24h、`from >= to`、或点数超过 **2016**（7d ÷ 5m 的桶数；不是静默截断）都是 400；未知 agent 或别的租户一律 404 `NOT_FOUND`（不泄存在性）。无数据返回空 `points`，不补 0；内存/磁盘按百分比，主机报 0 总量时该指标缺席。授到 `READ_AGENTS`（含 OBSERVER），读不入链。 |

| `POST /api/v1/enrollment-codes` | `{agentName, ttlSeconds}` | 201 + `{code, expiresAtEpochMillis}` | **明文码只在这一次出现**，库里只存摘要 |
| `POST /api/v1/agent/enrollment` | `{code, publicKey, agentVersion}` | 201 + `{agentId}` | 机器侧入口，**不需要 CSRF**（它没有会话，码本身就是凭据且一次一用）。`publicKey` 必须是规范 Ed25519 X.509 SPKI 的 hex；大小写等价，非法 key 返回 400 `INVALID_AGENT_PUBLIC_KEY` 且不兑换代码。撤销后可用新代码、同 key/name 重新纳管并生成新 AgentId；旧代码不会复活旧身份 |

机器 WebSocket 的兼容契约：`MsgType` 只增不改；控制面遇到未知消息类型码时按 append-only 约定忽略并记 `agent_frames_ignored{reason="unknown-type"}`，**不关闭会话**；信封可读但 body 无法解析时只丢弃该帧（`reason="malformed-body"`），该机器在途的命令、构建、文件传输与升级继续。只有信封本身不可读（缺 type/seq/version）或协议 2.0 已删除的 `COMMAND_DISPATCH` 才回 ERROR 并关闭。

### 资产（SSH）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/assets` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id, name, host, port, username, authType, hostKeyFingerprint, remark, createdAtEpochMillis, updatedAtEpochMillis}], total, size, current, pages}` | 只有当前租户的；**读面没有秘密字段** |
| `GET /api/v1/assets/{id}` | — | `AssetView` | 另一个租户的 id 与不存在的 id 同形：404 `NOT_FOUND` |
| `POST /api/v1/assets` | `{name, host, port, username, password? 或 privateKey?, passphrase?, remark?}` | 201 + `AssetView` | 口令与私钥**二选一**；`authType` 由服务端从所给的那一项推出 |
| `PUT /api/v1/assets/{id}` | 同上；**秘密字段省略 = 保持原凭据** | 200 + `AssetView` | 带新凭据即换发并记 `asset.credential.rotate` |
| `DELETE /api/v1/assets/{id}` | — | 204 | 行与已存凭据一起消失；审计链保留删除；**本实例上这台资产的活终端会话一并关掉** |
| `POST /api/v1/assets/{id}/probe` | — | `{hostKeyFingerprint, pinnedNow}` | 只连接与认证，不开 shell；首次成功钉住主机指纹 |
| `POST /api/v1/assets/{id}/host-key/reset` | — | 204 | 人工核对后清空钉住的指纹；下一次探测重新钉 |
| `POST /api/v1/assets/{id}/terminal-ticket` | — | `{ticket, expiresAtEpochMillis, wsPath}` | 一次性票据（256 位随机串，库里只存摘要，单次使用、30 秒过期）；资产**必须先钉住主机指纹**，否则 409 `HOST_KEY_UNPINNED`；限额不足 429 `TERMINAL_LIMIT` |
| `GET /api/v1/assets/{id}/files` | `?path=/`（缺省 `/`） | `{path, parent, entries:[{name, type, size, mtimeEpochMillis, mode, owner, group, link, editable}]}` | 只读列目录。`type` 是 `FILE`/`DIR`/`LINK`/`OTHER`；目录在前、再按名称排序。`LINK` 带 `link` 目标文本但**不跟随**；`editable` 是 1 MiB/普通文件的预判。授到 `READ_FILES`（OWNER+OPERATOR，OBSERVER 403）；**列目录不入审计链**。**整个文件族（本行以下所有 `/files` 端点）都要求资产已钉住主机指纹**：未 `probe` 过 → 409 `HOST_KEY_UNPINNED`，与终端同规则——未钉指纹的连接会把存储的凭据交给任意应答者 |
| `GET /api/v1/assets/{id}/files/text` | `?path=` | `{path, content, sha256, size, mode, mtimeEpochMillis, owner, group}` | 读 UTF-8 文本；超过 1 MiB、含 NUL、非 UTF-8、符号链接或非普通文件 → 400 `INVALID_REQUEST` 并说明原因；不存在 → 404 `NOT_FOUND`；主机自己拒绝 → 403 `FORBIDDEN`。每次尝试写一条 `file.download`（含失败），detail 带路径、字节与摘要，**不写内容** |
| `GET /api/v1/assets/{id}/files/content` | `?path=` | 整文件字节 + `X-File-Sha256` + `Content-Disposition` | 下载；先在 spool 落盘再写响应，所以拒绝仍是状态码。符号链接不跟随；目录/其他类型 400。同样记 `file.download` |
| `PUT /api/v1/assets/{id}/files/text` | `{path, content, expectedSha256}` | `{path, size, sha256}` | 改文本。`expectedSha256` 必填且必须是读面给的摘要；不一致 409 `CONFLICT`，不覆盖。内容 > 1 MiB 或目标不是普通文件 400。写远程临时文件再 rename，记 `file.write` |
| `POST /api/v1/assets/{id}/files` | multipart：`path`, `replace`(默认 false), `file` | 201 + `{path, size, sha256}` | 上传一个文件。已存在且 `replace=false` → 409 `CONFLICT`；`replace=true` 才覆盖。空文件 400；落在 spool 测量后上传，临时文件必清。记 `file.upload` |
| `DELETE /api/v1/assets/{id}/files` | `?path=&recursive=false` | 204 | 删除。目录必须 `recursive=true`，否则 400；`/` 永远拒绝；链接只删链接本身。记 `file.delete` |
| `POST /api/v1/assets/{id}/files/mkdir` | `{path}` | 201 + `{path}` | 新建目录；父目录必须存在，已存在 409 `CONFLICT`。记 `file.mkdir` |
| `POST /api/v1/assets/{id}/files/rename` | `{path, newName}` | 200 | 同目录内改名；`newName` 必须是一个路径段；新名已存在 409；`/` 拒绝。记 `file.rename` |
| `POST /api/v1/assets/{id}/files/chmod` | `{path, mode}` | 200 | 改权限。`mode` 是四位八进制字符串 `0000`–`0777`（列表/读面给的形状，首位必须是 `0`），不含 setuid/setgid/sticky；形状不对 400，`/` 与符号链接 400（SFTP v3 没有 lchmod，改链接会改到目标），不存在 404，主机拒绝 403。每次尝试一条 `file.chmod`，detail 带 `mode=` 与 `outcome=` |
| `POST /api/v1/assets/{id}/files/extract` | `{path, targetPath, replace}` | 200 + `{files, bytes}` | 解压。只接受 `.zip`/`.tar.gz`/`.tgz`；`targetPath` 必须已存在且是目录。压缩包上限 64 MiB、解压后 512 MiB / 10,000 条目；绝对路径、`..`、链接与设备条目让整次失败（400）；`replace=false` 时任一目标已存在 409，且不先上传任何文件；`replace=true` 覆盖文件、合并目录。每次尝试一条 `file.extract`，detail 带 `files=`/`bytes=`/`outcome=`，上传开始后失败写 `reason=partial files=N` |
| `POST /api/v1/assets/{id}/files/compress` | `{paths[], targetPath, replace}` | 200 + `{path, size, sha256}` | 把选中项压成一个 zip。`targetPath` 必须以 `.zip` 结尾且与选中项同父目录；条目名相对该父目录。选中 `/`、包含压缩包自身、链接或特殊文件 → 400；选中总量上限 512 MiB。`replace=false` 且目标已存在 409。记 `file.compress`，detail 带 `bytes=`/`sha256=`/`format=zip` |

**写路由授权**：八条都授到 `MANAGE_FILES`（OWNER+OPERATOR，OBSERVER 403）；失败也写审计，detail 带路径与原因，**不写文件内容、不写凭据**。

**路径规则**（文件读写路由共用）：只接受以 `/` 开头的绝对 POSIX 路径；`\0`、换行与相对路径在打开连接前 400；空段、`.`、`..` 归一化，根是 `/`（OS 账号就是边界）。**文件宿主机的权限拒绝是 403 但话里点名是主机拒绝**，不是平台角色不够——两者的修法不同。

**终端不是一条 REST 路由**：`WS /api/v1/assets/{id}/terminal?ticket=…`，只允许同源 Origin；帧是 JSON 文本（上行 `input`/`resize`，下行 `ready`/`output`/`exit`/`error`）。票据无效或过期时服务端发 `error` 帧（`TERMINAL_TICKET_EXPIRED`）再关连接；连接失败/认证失败/指纹变更分别以 `ASSET_UNREACHABLE`/`SSH_AUTH_FAILED`/`HOST_KEY_CHANGED` 的 error 帧到达。审计只记 `terminal.open` 与 `terminal.close`（开关与时长），**不记按键**。

### 命令
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/agents/{agentId}/commands` | `{argv[], rootId?, relativePath?, pathPrepend?, timeoutMillis, environment?}` | 202 + `CommandRunAccepted = {runId}` | **异步**：这条请求立即返回，命令最长跑 `timeoutMillis`（上限 600000）。用 `GET .../commands/runs/{runId}` 轮询，`?after=` 是上一次看到的最后一个事件序号。六态 `QUEUED/RUNNING/SUCCEEDED/FAILED/ABORTED/TIMED_OUT`；超时是终态 `TIMED_OUT`（不再有 504），结果丢失是 `FAILED` + `failureReason=RESULT_LOST`。`exitCode` 可以是 `null`（被中止、超时或结果丢失）。目录只有根式一种写法：`rootId` + `relativePath`（由 agent 在本机解析，`relativePath` 不能脱离 `rootId`，否则 400）；两者都省略表示不指定目录，用 agent 自己的工作目录。命令只走 V2 帧，只发给声明了 `exec.policy` 的机器；旧机器得到 `FAILED` + `failureReason=AGENT_POLICY_UNSUPPORTED`。调用方无 `COMMAND_ENVIRONMENT` 时 env 叠加层被丢弃而不是整条拒绝，运行行以 `environmentDropped=true` 标注 |
| `GET /api/v1/agents/{agentId}/commands/runs/{runId}` | `?after=0&limit=100` | `CommandRunView = {runId, agentId, commandId, scriptId?, status, failureReason?, exitCode?, stdoutSha256?, stdoutBytes, stderrSha256?, stderrBytes, truncated, outputIncomplete, environmentDropped, createdAtEpochMillis, startedAtEpochMillis?, finishedAtEpochMillis?, events[]}` | 读的是运行行与 `after` 之后的状态事件；`limit` 上限 1000。授到 `READ_COMMANDS`（含 OBSERVER）。runId 属于别的机器是 404。结果只有摘要与字节数，没有输出文本；结果按 7 天保留。`environmentDropped` 为真表示调用方请求的环境变量因缺少 `COMMAND_ENVIRONMENT` 被丢弃 |
| `GET /api/v1/agents/{agentId}/commands` | `?limit=50` | `{observedAtEpochMillis, heartbeatIntervalMillis, runningCommandsAdvertised, commands:[{commandId, agentId, firstReportedAtEpochMillis, reportedAtEpochMillis}]}` | 读的是**共享镜像表**，所以任何实例都能读到别的实例服务的机器在跑什么。**没有 argv**——这是刻意设计：它授到 OBSERVER。`observedAtEpochMillis` 是服务端这次读的时刻（不是行里的上报时刻），配合 `heartbeatIntervalMillis` 才能说清空表最旧可能是什么时候；**空表也不等于空闲**：`runningCommandsAdvertised` 说的是这台机器**有没有广告过**运行中命令上报（持久化在机器名册上，所以不持有会话的实例也答得上）。`false` + 空表 = 它从未答应上报，可能正在跑而平台看不见；`true` + 空表 = 它答应过而此刻没有运行中命令，最旧也只落后一拍 |
| `POST /api/v1/agents/{agentId}/commands/{commandId}/abort` | `?reason=…`（可空） | 202 + `AbortView = {commandId, outcome, detail}` | `outcome` 是**两档**：`aborting`（本实例持有会话、帧已经发出去）或 `recorded`（指令登记下来，由持有会话的实例在下一拍投递）。409 = 这台机器的报告说它没在跑这个 id；400 + `NOT_SUPPORTED` = 这台机器没广告过中止能力；400 = id 长过列宽 |
| `GET /api/v1/agents/{agentId}/commands/{commandId}/instruction` | — | `{commandId, state, requestedAtEpochMillis, expiresAtEpochMillis, stateAtEpochMillis}` | 答这条中止指令**变成了什么**：`PENDING` 还挂着待投递、`DELIVERED` 驱动者已把帧送出、`EXPIRED` 一天窗口内没人投递、`ABSENT` 没有这一行（从未申请，或痕迹已被清掉）。**`DELIVERED` 只说帧送出去了，不声称命令已停、更不声称已执行**。`stateAtEpochMillis` 是进入当前状态的时刻（投递时刻 / 过期时刻）；`ABSENT` 时三个时刻都是 `null`。终态行与待投递行留同一个一天窗口再被清掉，所以这个区分有一天可问。授到 OBSERVER，不回显 `reason`；不存在的 id 也是 200 `state=ABSENT`，不是 404 |

### Docker（只读）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/agents/{agentId}/docker/containers` | — | `[{id,name,image,state,status}]` | 含已停止的容器（`docker ps -a`）。**不含环境变量、挂载与 inspect 原文**：读面不该成为从客户机取密钥的捷径。授到 `READ_DOCKER`（OWNER+OPERATOR，与读文件、开终端同档）；不写审计链。 |
| `GET /api/v1/agents/{agentId}/docker/containers/{containerId}/logs` | `?tail=200&follow=false` | `application/x-ndjson` 流：每块一行 `{"text":"…"}`，最后一行是 `{"closed":"COMPLETED"}`（或 `CANCELLED`）或 `{"failed":"TIMED_OUT"}` | 容器日志：默认取最近 200 行的快照，`follow=true` 时快照之后继续跟到容器停止或客户端断开。`tail` 范围 1..1000，越界 400 `INVALID_REQUEST`，非数字 400 `MALFORMED_PARAMETER`。授到 `READ_DOCKER`（OWNER+OPERATOR）；**不写审计链**；响应带 `Cache-Control: no-store`。开流前的拒绝码与其他 Docker 读路由相同（`409 DOCKER_NOT_SUPPORTED` / `502 DOCKER_FAILED` / `504 DOCKER_TIMEOUT` / `503`）；开流后的失败只作为 `failed` 事件到达（`TIMED_OUT`、`SESSION_GONE`、`BUSY` 等）。客户端读得太慢时平台以 `failed=SLOW_CONSUMER` 结束流，不会无声丢行。 |
| `GET /api/v1/agents/{agentId}/docker/images` | — | `[{id,repoTags[],sizeBytes,createdEpochSeconds}]` | `repoTags` 可以是空数组（悬空镜像），按引擎原样给出。 |
| `GET /api/v1/agents/{agentId}/docker/networks` | — | `[{id,name,driver,scope}]` | — |
| `GET /api/v1/agents/{agentId}/docker/volumes` | — | `[{name,driver,mountpoint}]` | — |

| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/start` | — | 204 | 启动一个容器。动作只在引擎接受后才入审计链（`docker.container.start`），detail 只有容器。 |
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/stop` | — | 204 | 停止；等容器的宽限期（引擎默认 10 秒），平台自己的期限是 30 秒。 |
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/restart` | — | 204 | 重启。 |
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/pause` | — | 204 | 暂停。 |
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/unpause` | — | 204 | 恢复一个被暂停的容器；与 pause 成对，不留单向门。 |
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/remove` | `?force=true`（可选，默认 false） | 204 | 删除容器；`force` 只在这一条上有意义。 |

四种失败各有状态码：`409 DOCKER_NOT_SUPPORTED`（这台 agent 没广告 `docker`，请求根本没发）、`502 DOCKER_FAILED`（引擎没应答或答的形状不对）、`504 DOCKER_TIMEOUT`（10 秒内没答）、`503`（这台机器在本实例上没有活动会话）。这些读请求都不进审计链。容器日志流在响应开始前同样用这四个码拒绝；**一旦流开始，失败只作为 `{"failed":"…"}` 事件到达**（`TIMED_OUT`、`SESSION_GONE`、`BUSY`、`SLOW_CONSUMER` 等），因为状态行已经发出去了。

### Docker Swarm
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/agents/{agentId}/docker/swarm/nodes` | — | `[{id,name,address,state,role,availability}]` | 集群节点。`state`/`role`/`availability` 是引擎自己的词（`READY`/`MANAGER`/`ACTIVE`…）；`name` 是集群认识这个节点的名字。授到 `READ_DOCKER`（OWNER+OPERATOR，与读容器同一档）；不写审计链。 |
| `GET /api/v1/agents/{agentId}/docker/swarm/services` | — | `[{id,name,image,mode,replicas,spec,version}]` | 集群服务。`mode` 是 `REPLICATED` 或 `GLOBAL`；`replicas` 是复制型服务要的副本数，全局型服务没有自己的数（0）；`spec` 与 `version` 是编辑抽屉要的全量规格与引擎版本，旧 agent 回 null。 |
| `GET /api/v1/agents/{agentId}/docker/swarm/tasks` | — | `[{id,name,serviceId,nodeId,desiredState,state}]` | 集群正在跑的任务。`desiredState` 是调度器要的，`state` 是它实际的；两者不同就是有东西不对。 |
| `POST /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/remove` | `{confirmName}` | 204 | 删除一个服务；`confirmName` 等于服务名才执行。 |
| `POST /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/image` | `{image, version}` | 204 | 换镜像；`version` 是乐观并发令牌。 |
| `POST /api/v1/agents/{agentId}/docker/swarm/services` | `{version, spec}` | 201 + `{id,created}` | 按全量服务规格创建服务；引擎分配 id。`spec` 含模式/副本、镜像、hostname、args、command、env、volumes、resources、ports、update/rollback，字段在协议层逐组有界。 |
| `PUT /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}` | `{version, spec}` | 200 + `{id,created:false}` | 按全量规格重写已有服务；`version` 是读服务时的引擎版本，并发改动会被引擎拒绝。 |
| `POST /api/v1/agents/{agentId}/docker/swarm/init` | `{confirmInit, listenAddr?, advertiseAddr?, force?}` | 204 | 把这台机器变成新集群的第一个 manager；`confirmInit` 必须为 true。授到 `MANAGE_DOCKER_SWARM_CLUSTER`（OWNER）；审计 `docker.swarm.init`。 |
| `POST /api/v1/agents/{agentId}/docker/swarm/join` | `{confirmJoin, remoteAddrs, joinToken, listenAddr?, advertiseAddr?}` | 204 | 加入已有集群；`confirmJoin` 必须为 true，token 只到引擎、不进审计链。 |
| `POST /api/v1/agents/{agentId}/docker/swarm/leave` | `{confirmSwarmId, force}` | 204 | 退出集群；`confirmSwarmId` 必须等于引擎当前集群 id，`force` 必须显式给。 |
| `POST /api/v1/agents/{agentId}/docker/swarm/nodes/{nodeId}/remove` | `{confirmNodeId}` | 204 | 移除一个节点；`confirmNodeId` 必须等于路径里的节点 id。 |
| `PUT /api/v1/agents/{agentId}/docker/swarm/nodes/{nodeId}` | `{availability?, role?}` | 204 | 改节点可用性（`ACTIVE`/`PAUSE`/`DRAIN`）或角色（`WORKER`/`MANAGER`），至少给一个。 |
| `GET /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/logs` | `?tail=&follow=` | NDJSON | 跟随一个服务的日志；每行 `{"text":...}`，最后一行是 `{"closed":"COMPLETED"}`、`{"closed":"CANCELLED"}` 或 `{"failed":...}`（含 `TIMED_OUT`、`SWARM_UNAVAILABLE`、`SWARM_REJECTED`）。授 `READ_DOCKER`，不写审计链；tail 1–1000 默认 200。 |
| `GET /api/v1/agents/{agentId}/docker/swarm/tasks/{taskId}/logs` | `?tail=&follow=` | NDJSON | 一个任务的日志，形状同上；任务是单个副本自己的输出，服务是 manager 的聚合。 |

三条读路由走 agent 协议取数，按协议层的有界窗口处理（agent 把列表截到 500 条、约 200 KB 正文），**不做数据库分页**；被截断时响应带 `X-LightningPom-Truncated: true`。

集群的真相是 **manager 那台机器的引擎**：平台不留一份会漂的集群记录，也不猜哪台是 manager。因此**这台机器不是 manager、没加入 Swarm 或引擎不可达**时，由引擎自己拒绝，平台把它译成 `409 SWARM_UNAVAILABLE`——操作员的下一步是换一台 manager，而不是在这里重试。引擎明确拒绝了这个问题是 `502 SWARM_REJECTED`；这台 agent 没广告 `docker.swarm` 能力（老 agent）时是 `409 DOCKER_NOT_SUPPORTED`（请求根本没发出去）；十秒没答是 `504 DOCKER_TIMEOUT`；本实例上没有这台机器的活动会话是 `503`。三条读路由都不进审计链。

服务变更两条走同样的失败码，另有两种引擎拒绝：**删除服务**的 `{confirmName}` 必须等于引擎报出的服务名——agent 在发包前拿引擎里的名字核对，名字不符就是 `502 SWARM_REJECTED`；绕过界面直接调 API 也一样要报出名字。**换镜像**的 `{image,version}` 里 `version` 是读服务时拿到的引擎版本，agent 在更新前核对它是否仍是当前版本，改变了就是 `502 SWARM_REJECTED`（两人同时改不会互相覆盖）。两条授到 `MANAGE_DOCKER_SWARM_SERVICE`（OWNER+OPERATOR，日常运维档；集群与节点生命周期是另一个 owner-only 动作）。两条都在引擎接受后各写一条审计：`docker.swarm.service.remove` / `docker.swarm.service.image_update`，detail 只记服务（换镜像另记镜像与版本），**confirmName 是意图不是结果，不进链**。

全量 upsert 两条写同一档 `MANAGE_DOCKER_SWARM_SERVICE`，各写一条审计 `docker.swarm.service.create` / `docker.swarm.service.update`：detail 只有服务 id 与名字，**spec 里的 env、volume 路径和 command 是客户内容，一行都不进链**。创建的响应带回引擎分配的 id；更新要带读服务时拿到的 `version`，引擎在版本已变时回 `502 SWARM_REJECTED`，不会静默覆盖另一位操作员。创建与重写都不做二次确认（不针对既有对象做破坏），危险确认只对删除保留。
### Docker（镜像与私有仓库）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/agents/{agentId}/docker/images/pull` | `{image, registryHost?}` | 202 + `{pullId}` | 在请求线程做授权、镜像引用边界与注册中心查找，然后异步拉取。`registryHost` 必须能在本租户的 `docker_registry` 里找到，否则 404 `NOT_FOUND`；无此字段是匿名拉取。授到 `MANAGE_DOCKER`（OWNER+OPERATOR）。 |
| `GET /api/v1/agents/{agentId}/docker/images/pulls/{pullId}` | — | `{id,image,state,status,current,total,reason,updatedAtEpochMillis}` | `state` 是 `RUNNING`/`SUCCEEDED`/`FAILED`；`status` 与 `current`/`total` 是引擎最近的进度，`reason` 只在失败时出现（`FAILED`/`TIMED_OUT`/`NOT_SUPPORTED`）。完成态在本实例内存里保留一小时；别的实例返回 404。 |
| `POST /api/v1/agents/{agentId}/docker/images/remove` | `{image, force?}` | 204 | 删除镜像；`force` 才会删仍被容器引用的镜像。 |
| `POST /api/v1/docker-registries` | `{host, username, secret}` | 201 + `{id,host,username,createdBy,createdAtEpochMillis}` | 建一行私有仓库凭据；host 会去空白并转小写，租户内重复 409 `NAME_TAKEN`。**只给 OWNER**（`MANAGE_DOCKER_REGISTRY`）；响应里没有 secret，也没有密文。 |
| `GET /api/v1/docker-registries` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id,host,username,createdBy,createdAtEpochMillis}], total, size, current, pages}` | 列本租户的仓库；授到 `READ_DOCKER`。 |
| `DELETE /api/v1/docker-registries/{id}` | — | 204 | 忘记一行；未知 id 404 `NOT_FOUND`，只给 OWNER。 |

`pull` 的成功与失败都入审计链（`docker.image.pull`），detail 记镜像、结果、失败原因类别与耗时；`remove` 与注册中心的建/删同样入链，secret 永不入链。拉取的 409/502/504 不会从 202 的请求上返回，而是落在 `pullId` 的 `state=FAILED` 与 `reason` 里；`503` 仍在预备阶段回答（这台机器在本实例上没有活动会话）。

### 告警通道

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `POST` | `/api/v1/alert-channels` | `{name,kind,provider?,enabled,email?,webhook?}` | 201 + `{id,name,kind,provider,endpointHint,enabled,createdBy,createdAtEpochMillis,updatedBy,updatedAtEpochMillis}` | 建一条通知通道。`kind` 是 `EMAIL` 或 `WEBHOOK`；email 的 config 是 `{host,port,username,password,fromAddress,fromName,toAddress,security,timeoutMillis}`，webhook 是 `{url,provider,signingSecret,timeoutMillis}`。`security` 只接受 `STARTTLS` 或 `TLS`（缺省 `STARTTLS`）；`NONE` 会把密码与告警正文明文送出，创建时直接 400 拒绝。整块 config 进信封，响应与列表都不带 secret 或密文；租户内重名 409 `NAME_TAKEN`。**只给 OWNER**（`MANAGE_ALERT_CHANNELS`）。 |
| `GET` | `/api/v1/alert-channels` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[...], total, size, current, pages}` | 列本租户的通道；授到 `READ_ALERTS`（OWNER/OPERATOR/OBSERVER），只回 `endpointHint` 的 host。 |
| `PUT` | `/api/v1/alert-channels/{channelId}` | 同 create | 200 + 同一视图 | 整行替换名称、config 与启停；未知 id 404。**只给 OWNER**。 |
| `DELETE` | `/api/v1/alert-channels/{channelId}` | — | 204 | 忘记一条通道；未知 id 404。**只给 OWNER**。 |
| `POST` | `/api/v1/alert-channels/{channelId}/test` | — | 200 + `{sent,detail}` | 用存储的 config 发一条固定测试消息；`detail` 最多 400 字符且不含 secret。**只给 OWNER**，写 `alert.channel.test` 审计。 |

出站 webhook 默认只允许 `https`，并拒绝 loopback/私网/链路本地/组播/云元数据地址；部署可用 `lightningpom.alerts.outbound.allow-http`、`allow-private`、`allowed-hosts` 显式放开。`GENERIC` webhook 必须配签名 secret，请求带 `X-LightningPom-Timestamp` 与 `X-LightningPom-Signature: sha256=hex(HMAC-SHA256(secret, timestamp + "." + body))`；钉钉按平台约定加 `timestamp`/`sign`，企业微信不签名；飞书机器人（`FEISHU`）在消息体内加 `timestamp`/`sign`（HMAC-SHA256 后 Base64），HTTP 200 但响应体 `code` 非 0 视为发送失败。

### 告警规则

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `POST` | `/api/v1/alert-rules` | `{name,type,severity,enabled,params,repeatMinutes,resolveAfterClean,notifyOnResolve,ownerUserIds,channelIds}` | 201 + 规则视图 | 建一条规则。`type` 是 `AGENT_STALE`/`TRANSFER_STALLED`/`TRANSFER_FAILED`/`BUILD_FAILED`/`RELEASE_FAILED_OR_PARTIAL`；`params` 按类型取 `staleMinutes`/`stalledMinutes`/`windowMinutes`（+ `failures`）；负责人须为本租户成员、通道须为本租户启用行，1–20 个负责人、1–10 个通道。**OWNER/OPERATOR**（`MANAGE_ALERTS`）。 |
| `GET` | `/api/v1/alert-rules` | `?current=1&size=20` | `{records:[规则视图], total, size, current, pages}` | 列规则；授到 `READ_ALERTS`（三角色）。 |
| `PUT` | `/api/v1/alert-rules/{ruleId}` | 同 create | 200 + 规则视图 | 整行替换（名称/类型/参数/负责人/通道/启停/重发间隔/resolve 次数/收口通知）；静默戳保留。未知 id 404。**OWNER/OPERATOR**。 |
| `DELETE` | `/api/v1/alert-rules/{ruleId}` | — | 204 | 删规则与两条 join；未知 id 404。**OWNER/OPERATOR**。 |
| `POST` | `/api/v1/alert-rules/{ruleId}/silence` | `{silentUntilEpochMillis}` | 200 + 规则视图 | `silentUntilEpochMillis` 为未来时刻则设静默，`null`/空串清除；过去时刻 400。静默只压投递，事件与状态仍走。**OWNER/OPERATOR**，写 `alert.rule.silence`。 |
| `POST` | `/api/v1/alert-rules/{ruleId}/preview` | — | `{ruleId,evaluatedAtEpochMillis,complete,candidates:[{targetKey,value,threshold,verdict}]}` | 按当前快照试算，不写状态、不写事件；`verdict` 是 `TRUE/FALSE/UNKNOWN`，`complete=false` 表示有界扫描截断。授到 `READ_ALERTS`。 |

规则视图含 `params`、负责人 id、通道 id 与 `silentUntilEpochMillis`；试算与评估器共用同一份共享谓词核，没有第二条判定路径。

### 告警事件

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/alert-events` | `?ruleId=&current=1&size=20` | `{records:[{id,tenant,ruleId,targetKey,state,value,threshold,dataUntrusted,evaluatedAtEpochMillis,evaluatorInstance}], total, size, current, pages}` | 告警状态迁移日志，新到旧；`state` 是 `FIRING`/`RESOLVED`，`evaluatorInstance` 是评估它的实例。授到 `READ_ALERTS`；读不入链。 |

### 告警投递

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/alert-deliveries` | `?current=1&size=20` | `{records:[{id,tenant,eventId,channelId,kind,status,attempts,resendCount,nextAttemptAtEpochMillis,lastAttemptAtEpochMillis,lastError,createdAtEpochMillis}], total, size, current, pages}` | 列投递；`kind` 是 `ALERT`/`TEST`，`status` 是 `PENDING`/`SENT`/`DEAD`。授到 `READ_ALERTS`。 |
| `POST` | `/api/v1/alert-deliveries/{deliveryId}/resend` | — | 200 + 投递视图 | 原行重置为 `PENDING`、attempts 归零、`nextAttemptAtEpochMillis=now`、`resendCount+1`，保留 `lastError`；**OWNER/OPERATOR**（`MANAGE_ALERTS`），写 `alert.delivery.resend`。 |

### 告警汇总

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/alerts/summary` | — | `{rules:{total,enabled,bySeverity:{CRITICAL,WARNING,INFO}}, deliveries:{total,byStatus:{PENDING,SENT,DEAD}}}` | 本租户告警计数：规则总数/启用数按严重度分桶，投递总数按状态分桶；每个桶即使为零也出现，空租户与没读到不会长得一样。两条聚合 SQL 都在租户过滤内计数，不读行；授到 `READ_ALERTS`（三角色），租户取当前会话，读不入链。 |

### 多类型监控（monitor-items）

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/monitor-items` | — | `{records:[MonitorItemView]}` | 本租户全部监控项（名称、类型、目标、状态、周期、最近检测与通知时间）；授到 `READ_ALERTS`。 |
| `POST` | `/api/v1/monitor-items` | `{name,kind,target,metric?,threshold?,intervalMinutes,repeatMinutes?,enabled?,channelIds?}` | 201 + `MonitorItemView` | 新建监控项。`kind` 为 `HTTP`/`SSL`/`PORT`/`NODE_THRESHOLD`/`SERVICE_STATUS`；目标按类型校验（非法目标 400 并给出中文原因）；`channelIds` 最多 10 个且须属于本租户；需 `MANAGE_ALERTS`，写 `alert.monitor.create` 审计；创建后 `nextCheckAtEpochMillis=now`，下一次调度立即检查。 |
| `GET` | `/api/v1/monitor-items/{itemId}` | — | `MonitorItemView` | 单个监控项；未知 id 404；授到 `READ_ALERTS`。 |
| `PUT` | `/api/v1/monitor-items/{itemId}` | 同 create | 200 + `MonitorItemView` | 整行替换配置、启停与渠道（`kind` 不可改）；保留最近状态列；`nextCheckAtEpochMillis=now`；需 `MANAGE_ALERTS`，写 `alert.monitor.update` 审计。 |
| `DELETE` | `/api/v1/monitor-items/{itemId}` | — | 204 | 删除监控项及其检测历史、待发通知；需 `MANAGE_ALERTS`，写 `alert.monitor.delete` 审计。 |
| `GET` | `/api/v1/monitor-items/{itemId}/checks` | `?fromEpochMillis=&toEpochMillis=&limit=200`（limit 1–500） | `{records:[MonitorCheckView]}` | 检测历史（新到旧）：时刻、`UP`/`DOWN`、数值读数（响应毫秒/剩余天数/使用率百分比，可为空）、结果说明；授到 `READ_ALERTS`。 |
| `GET` | `/api/v1/monitor-items/{itemId}/notifications` | `?limit=50`（1–200） | `{records:[MonitorNotificationView]}` | 通知记录（新到旧）：`DOWN`/`RECOVERY`、渠道、`PENDING`/`SENT`/`DEAD`、尝试次数与失败原因；授到 `READ_ALERTS`。 |

调度器（`lightningpom.monitor.scan-millis`，默认 15000）按 `nextCheckAtEpochMillis` 扫描到期且启用的监控项，逐条以实现/禁用开关和 `next_check_at` 比较交换认领（多实例不会重复探测）；检测状态变化 `UP→DOWN` 通知、`DOWN→UP` 发恢复通知、持续 `DOWN` 仅当超过 `repeatMinutes` 才重复通知。探测出站受 `lightningpom.monitor.probe.allow-private` 控制（默认 `true` 以支持内网监控，`false` 时拒绝本机/私网/链路本地/ULA 目标；云元数据地址始终拒绝）。检测历史默认保留 30 天（`lightningpom.monitor.history-retention-days`）。审计读侧的 `AuditEntry` 另带读时派生的 `sourceIp`/`ipScope`/`ipLocation`（不落库、不入哈希）。

### 证书管理

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/system/certificates` | — | `[{id,name,purpose,notBefore,notAfter,fingerprint,expiry,certificatePem,enabled,createdBy,createdAtEpochMillis}]` | 列证书；私钥永不出库面；platform admin only |
| `POST` | `/api/v1/system/certificates` | `{name,purpose,certificatePem,privateKeyPem}` | 201 + 证书视图 | 解析 X.509/PKCS#8、验密钥匹配、AES-GCM 入库；写 `system.certificate.create` |
| `DELETE` | `/api/v1/system/certificates/{id}` | — | 204 | 删行；写 `system.certificate.delete` |

### 系统信息与配置

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/system/info` | — | `{version, database, instance}` | 只读安装信息；platform admin only |
| `GET` | `/api/v1/system/config` | — | `{site.name, site.base-url, metrics.raw-retention-hours, metrics.rollup-retention-days}` | 强类型设置；未写的键回默认值（`LightningPom`/空串/24/7） |
| `PUT` | `/api/v1/system/config` | `{values:{key:value}}` | 200 + 全量设置 | 只接受四个注册键；未知键/坏 URL/空名 400；`metrics.raw-retention-hours` 1..168，`metrics.rollup-retention-days` 2..30；写 `system.config.update` |

### 系统备份

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/system/backups` | — | `[{id, formatVersion, createdAtEpochMillis, sizeBytes, sha256, offsite, status, createdBy, note}]` | 列平台备份；平台管理员 only |
| `POST` | `/api/v1/system/backups` | `{note?}` | 201 + 备份视图 | 一致性快照 + AES-256-GCM 加密；key 未配置 503 |
| `DELETE` | `/api/v1/system/backups/{id}` | — | 204 | 删文件与行；审计 |
| `POST` | `/api/v1/system/backups/{id}/restore` | — | `{id, restartRequired:true}` | 解密/校验后落到 staging，不热替换；需停机执行 |

### 构建（构建配置）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/build-configs` | `{name, repositoryId, branch, buildCommand, type?, dockerfile?, imageTag?, artifactPaths[], retentionDays, scheduleCron?, newCommitOnly?}` | 201 + `{id,name,type,repositoryId,branch,buildCommand,dockerfile,imageTag,artifactPaths[],retentionDays,scheduleCron,newCommitOnly,updatedAtEpochMillis}` | 登记一条构建配置。`scheduleCron` 可省略/置空表示不配定时；填写时是五字段 cron（分 时 日 月 周），首跑时间由控制面算好，之后各实例用 DB 行租约竞争，只有抢到租约的实例开跑。`newCommitOnly` 缺省 false：为 true 时**自动触发**（WebHook、cron）先比分支头与最近一次成功运行构建的提交，相同则本次运行落 `UP_TO_DATE` 且不执行命令；**手动触发永不跳过**。`name` ≤64 字、租户内唯一（重复 409 `NAME_TAKEN`）；`repositoryId` 必须是本租户已登记的仓库（404 同形）；`branch` ≤128 字、字母数字点斜杠下划线；`artifactPaths` 1–8 条相对路径（禁 `..` 与绝对路径，逐条 ≤256 字）；`retentionDays` 1–365。`type` 缺省 `SHELL`：`SHELL` 要 `buildCommand` 且不许带 `dockerfile`/`imageTag`；`DOCKER` 要 `imageTag`（小写 Docker 引用，可带 tag），`dockerfile` 缺省 `Dockerfile`、必须是工作区内相对路径，`buildCommand` 留空。仓库为 SVN 时：`branch` 是 `HEAD` 或数字 revision（数字即固定该 revision），`type` 只能是 `SHELL`（容器构建只支持 git）。**产物**：构建成功时 runner 按 `artifactPaths` 收集——普通文件原样复制、目录用系统 tar 打成 `.tar.gz`，并写 `manifest.txt` 供后续发布；`retentionDays` 是 runner 本机保留工作区与产物的天数，构建开始时清理同一配置的过期目录。授到 `MANAGE_BUILDS`（OWNER+OPERATOR）。 |
| `GET /api/v1/build-configs` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{…同上}], total, size, current, pages}` | 列本租户的配置；授到 `READ_BUILDS`。 |
| `PUT /api/v1/build-configs/{id}` | 同上 + `updatedAtEpochMillis`（乐观快照） | 200 + `{…}` | 丢失竞态 409——读到的行已被他人先改，重读再试。 |
| `DELETE /api/v1/build-configs/{id}` | — | 204 | 忘记一条；未知 id 404 `NOT_FOUND`。 |
| `POST /api/v1/build-configs/{configId}/runs` | `{runnerId?, push?}` | 202 + `{runId}` | 起动一次构建，**不**等它跑完。不传 `runnerId` 时用唯一在线的构建 runner；没有/多个 409 `BUILD_RUNNER_NO_RUNNER`/`BUILD_RUNNER_AMBIGUOUS`，点名的不在线 409 `BUILD_RUNNER_OFFLINE`。`push=true` 时同一次运行在构建成功后把镜像推到 tag 里的 registry：tag 必须自带主机名（否则 400），本租户必须有该主机的登记行（否则 404），凭据从信封开、走帧、不进链；push 失败的运行是 `FAILED/PUSH_FAILED`（镜像已构建，未送达）。SVN 构建不能 `push`（400）。授到 `MANAGE_BUILDS`，审计 `build.run`。手动触发不比对提交；配置开了 `newCommitOnly` 时，WebHook/cron 触发仍先受理 202，由 runner 克隆后比对，未变化则落 `UP_TO_DATE`、不执行命令。构建成功后 runner 收集声明的产物；收集失败（路径缺失、符号链接、打包失败）落 `FAILED/ARTIFACT_MISSING` 或 `FAILED/ARTIFACT_FAILED`。 |
| `GET /api/v1/build-configs/{configId}/runs` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id,buildNo,status,exitCode,failureReason,commitSha,sourceRevision,runnerId,requestedBy,requestedAtEpochMillis,startedAtEpochMillis,finishedAtEpochMillis}], total, size, current, pages}` | 列这条配置的运行（新→旧）–200（默认 50），**不含转录**——转录归单次运行那条。未知配置 404 同形。授到 `READ_BUILDS`。 |
| `GET /api/v1/build-configs/{configId}/runs/{runId}?after=&limit=` | — | `{id,configId,buildNo,status,exitCode,failureReason,commitSha,sourceRevision,logTruncated,runnerId,requestedBy,requestedAtEpochMillis,startedAtEpochMillis,finishedAtEpochMillis,chunks[{sequence,stream,text}]}` | 轮询一次运行：`after` 是调用方已有的最后序号，`limit` 1–1000（默认 500）；租户或配置不符 404 同形。`status` 六态：`QUEUED`/`RUNNING`/`SUCCEEDED`/`FAILED`/`CANCELLED`/`UP_TO_DATE`；`UP_TO_DATE` 表示配置开了 `newCommitOnly` 且分支头已是最近一次成功构建的提交，命令未执行、`exitCode` 为空，`commitSha` 记它找到的那个提交；SVN 运行则用 `sourceRevision` 记 revision。`commitSha` 在克隆完成前失败（`GIT_FAILED`、`BUSY`、克隆期取消等）为空。SVN 运行的 `failureReason` 为 `SVN_AUTH_FAILED`/`SVN_FORBIDDEN`/`SVN_UNAVAILABLE`（客户端错误码分类），其余客户端失败仍是 `SVN_FAILED`。授到 `READ_BUILDS`。 |
| `DELETE /api/v1/build-configs/{configId}/runs/{runId}` | — | 204 | 停止一次运行；已终态也是 204（想让它停这件事已经为真）。授到 `MANAGE_BUILDS`，审计 `build.cancel`。 |
| `POST /api/v1/build-configs/{configId}/runs/{runId}/releases` | `{targets:[{targetAgentId, rootId, path, replaceExisting?}], preScriptId?, postScriptId?}` | 202 + `{releaseId}` | 把某次**成功**运行收集的产物发布到一到多台受管 agent（1–100 个目标）。每个 `targetAgentId` 必须是本租户在册且未撤销的 agent（runner 行 409 `NOT_DISPATCHABLE`，未知/已撤销 503 `AGENT_UNREACHABLE`）；`rootId` 是该 agent 服务的文件根，`path` 是根内**已存在**的目录（agent 不创建目录，可用前置脚本建）；同一批次内 `(agent, root, path)` 重复 400。发布按 runner 上的 `manifest.txt` **每个产物只 pull 一次**到控制面 spool，再 push 到每个健康目标；目录产物在 runner 侧已打成 `.tar.gz`。`preScriptId`/`postScriptId` 在每个目标上执行（不存在 404；某目标前置失败只失败该目标）。每个目标逐机确认，互不阻断；批次最终 `SUCCEEDED`（全成）/`PARTIAL`（部分成功）/`FAILED`（全败）。运行不是 `SUCCEEDED` 回 409 `BUILD_RELEASE_NOT_SUCCEEDED`；同一运行已有批次在跑回 409 `BUILD_RELEASE_ALREADY_RUNNING`。授到 `MANAGE_BUILDS`，审计 `build.release.start` / `build.release.finish`。**回滚捕获**：每个目标每次 push 之前，先把它当前那份文件 pull 回控制面 spool 并记 `build_release_file`；目标上没有这份文件记 `CREATED`（回滚时删除），有则记 `REPLACED` 并保留旧摘要与字节。manifest 从 v2 起带每个产物的字节数（旧 v1 仍可读，大小记为未知、预算改为逐文件实时量）；发布前按「产物和 × 目标数 × 3 ＋ 最大单产物」预估 spool 余量，捕获时再查真实余量。捕获失败会让该目标在写入前失败（`CAPTURE_FAILED`/`SPOOL_INSUFFICIENT`），不会盲写一台无法回滚的机器。 |
| `GET /api/v1/build-configs/{configId}/runs/{runId}/releases` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id,configId,runId,status,targetCount,succeededCount,failedCount,preScriptId,postScriptId,requestedBy,requestedAtEpochMillis,finishedAtEpochMillis,artifactCount,artifactBytes,failureReason,failureDetail,targets:[…]}], total, size, current, pages}` | 列这条运行最近的发布批次（新→旧）；`READ_BUILDS`。 |
| `GET /api/v1/build-configs/{configId}/runs/{runId}/releases/{releaseId}` | — | `{id,configId,runId,status,targetCount,succeededCount,failedCount,preScriptId,postScriptId,requestedBy,requestedAtEpochMillis,finishedAtEpochMillis,artifactCount,artifactBytes,failureReason,failureDetail,targets:[{id,agentId,rootId,targetPath,replaceExisting,status,artifactCount,artifactBytes,startedAtEpochMillis,finishedAtEpochMillis,failureReason,failureDetail}]}` | 轮询一个发布批次；批次 `status` 五态 `RUNNING`/`SUCCEEDED`/`PARTIAL`/`FAILED`/`CANCELLED`，目标行四态 `RUNNING`/`SUCCEEDED`/`FAILED`/`CANCELLED`。`CANCELLED` 目标不是失败：`failedCount` 只计真实失败，被取消的台数是 `targetCount - succeededCount - failedCount`；有成功又有取消时批次是 `PARTIAL`，零成功而有取消时才是 `CANCELLED`。`succeededCount`/`failedCount` 直接回答「成功 X 台 / 失败 Y 台」；`artifactCount`/`artifactBytes` 是**已送达**的投递数与字节（多目标按投递次数累计）。失败码：`RUNNER_LOST`、`MANIFEST_MISSING`、`MANIFEST_INVALID`、`PULL_FAILED`、`CAPTURE_FAILED`、`SPOOL_INSUFFICIENT`、`PUSH_FAILED`、`PRE_SCRIPT_FAILED`、`POST_SCRIPT_FAILED`、`TARGET_UNREACHABLE`、`INTERNAL`（目标行），批次全败时可能直接带共享原因，否则 `TARGETS_FAILED`；`failureDetail` ≤256 字。租户、配置或运行不符 404 同形。授到 `READ_BUILDS`。 |
| `POST /api/v1/build-releases/{id}/cancel` | — | 202 + 发布批次视图（同上方单条读） | **登记一次停止意图**，不直接停机器。标志写在批次行上，编排器在步骤边界读取：尚未开始的目标标 `CANCELLED`，正在推的目标先把当前文件推完再停，已成功的保留；全程不 abort 传输、不自动回滚。首次取消才入链（再次取消仍是 202 但不再写事件），409 `BUILD_RELEASE_ALREADY_FINISHED` 表示批次已终态；不存在或别的租户同答 409。授到 `MANAGE_BUILDS`，审计 `build.release.cancel`，detail 只记目标数与当时未终态的目标数，不写路径或根目录。 |
| `POST /api/v1/build-releases/{id}/rollback` | `{targetIds:[...], confirm}` | 202 + `{id,batchId,status,targetCount,succeededCount,failedCount,requestedBy,requestedAtEpochMillis,finishedAtEpochMillis}` | **文件级回滚**：把这次发布改过的文件恢复原样——`REPLACED` 用平台在发布前保留的旧内容推回，`CREATED` 删除，顺序与发布相反。只接受**已终态**的发布；`targetIds` 省略表示全部目标，`confirm` 必须是选中目标 id 用英文逗号连接的回执（对不上 400 `BUILD_ROLLBACK_CONFIRM_MISMATCH`，目标不属于这次发布 400 `BUILD_ROLLBACK_UNKNOWN_TARGET`）。备份已过保留期 409 `BUILD_ROLLBACK_BACKUP_EXPIRED`（整次拒绝并列出缺失文件），没有待回滚文件 409 `BUILD_ROLLBACK_NOTHING_TO_DO`，同一次发布已有回滚在跑 409 `BUILD_ROLLBACK_ALREADY_RUNNING`，发布仍在跑 409 `BUILD_RELEASE_STILL_RUNNING`，不存在或别的租户 404 `BUILD_RELEASE_NOT_FOUND`。取消语义不同：取消只停后续步骤，但已经写入的文件仍会被捕获，因此仍可回滚。授到 `MANAGE_RELEASE_ROLLBACK`（OWNER+OPERATOR），审计 `build.release.rollback`（detail 只记目标数与文件数）。 |
| `GET /api/v1/build-releases/{id}/rollbacks` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id,batchId,status,targetCount,succeededCount,failedCount,requestedBy,requestedAtEpochMillis,finishedAtEpochMillis}], total, size, current, pages}` | 一次发布的回滚历史（新→旧）；`status` 四态 `RUNNING`/`SUCCEEDED`/`PARTIAL`/`FAILED`，逐目标计数与回滚行一致。授到 `READ_BUILDS`。 |
| `GET /api/v1/build-configs/{configId}/releases` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{…同上方发布批次，含 targets}], total, size, current, pages}` | 列这条**配置**跨运行的发布历史（新→旧）。控制台的「回滚到上一个成功版本」读这一条：更早的成功批次可能属于一条已离开最近运行窗口的运行，只靠运行列表拼不出来。授到 `READ_BUILDS`。 |
| `GET /api/v1/build-configs/{configId}/runs/{runId}/releases/{releaseId}/steps?after=&limit=&targetId=` | — | `[{sequence,targetId,agentId,rootId,targetPath,step,status,detail,occurredAtEpochMillis}]` | 一个发布批次的**结构化步骤日志**，`after` 是调用方已持有的最后序号（默认 0），`limit` 1–1000（默认 200），`targetId` 可只看一台机器。`step` 七值 `PRE_SCRIPT`/`PULL`/`CAPTURE`/`PUSH`/`DELETE`/`POST_SCRIPT`/`FINISH`；`PULL` 是批次共享的拉取（`targetId`/`agentId`/`rootId`/`targetPath` 均为空），其余步骤属于一个目标。`status` 三值 `SUCCEEDED`/`FAILED`/`SKIPPED`（`SKIPPED` 表示没配脚本，不是失败）。`detail` 只记退出码、输出摘要/字节数与产物名，不搬输出文本；≤256 字。行数由请求上限决定（最多约 1,100 行）。租户、配置、运行、批次或目标不符 404 同形。授到 `READ_BUILDS`。 |
| `PUT /api/v1/build-configs/{configId}/hook` | `{secret}` | 204 | 给一条配置装上 WebHook 门（已有门则为轮换密钥）。`secret` 16–256 字；只存信封，永不回读。授到 `MANAGE_BUILDS`，审计 `build.hook.set`。 |
| `DELETE /api/v1/build-configs/{configId}/hook` | — | 204 | 拆掉这扇门；未知配置 404。授到 `MANAGE_BUILDS`，审计 `build.hook.clear`。 |
| `POST /api/v1/build-hooks/{configId}` | 任意（参与签名） | 202 + `{runId}` | **公开门，无会话**。请求头 `X-LightningPom-Timestamp`（Unix 秒）与 `X-LightningPom-Signature: sha256=<hex>`，签名是 `HMAC-SHA256(secret, timestamp + "." + body)`；时间戳偏离超过 5 分钟视为重放，拒答 401 `BUILD_HOOK_REJECTED`。配置不存在与未装门**同答 404**（不让外部探测哪些配置有门）。验过签后起动一次运行，审计 actor 记 `build-hook:<configId>`（门，不是用户），动词仍是 `build.run`。 |

三个写动词入审计链（`build.config.create`/`update`/`delete`，V49），detail 记 name/branch；删除一个仍被配置引用的仓库回 409（先删或改指向）。发布的两个动词（`build.release.start`/`finish`，V57/V58）单独成对，`build.release.cancel`（V87）在操作员登记停止时只写一次：start 由请求写下（detail 记配置名、运行、目标台数与机器名），每个目标的 finish 由编排在该目标结束时写下（detail 记状态、已送达数量/字节与失败码），批次的 finish 在扇出结束时写下（detail 记成功台数、失败台数与批次状态）。

### 流水线（二期）

流水线复用现有构建、脚本、发布与告警执行器，提供持久化线性编排、相邻 2–4 阶段的受限并行、人工审批、定时/签名 webhook、SCRIPT 多 agent fan-out、多上游发布和租户内模板库。`lightningpom.pipeline.enabled=false` 时迁移仍执行，但菜单、权限快照与本节路由全部关闭（404）。`READ_PIPELINES` 可见列表与运行状态；`READ_PIPELINE_DETAILS` 才可读定义、阶段、日志、产物和触发器；`MANAGE_PIPELINES` 才可写、触发、取消和重跑；`APPROVE_PIPELINES` 才可决定审批。OBSERVER 只有第一项，历史响应中的 `id` 为 `null`。

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/pipelines` | `?name=&enabled=&current=1&size=20` | `{records:[{id,name,enabled,definitionVersion,lastRunStatus,activeRunId,lastRunAtEpochMillis,updatedAtEpochMillis}],total,size,current,pages}` | 分页列表；OBSERVER 的 `definitionVersion=0`、`activeRunId=null`。 |
| `POST` | `/api/v1/pipelines` | `{name,description?,enabled?,stages:[SaveStage]}` | 201 + 定义详情 | 名称 ≤64、描述 ≤512、1–50 个阶段且至少一个启用。写 `pipeline.create`。 |
| `GET` | `/api/v1/pipelines/{id}` | — | 定义详情 | 软删除后 404。`READ_PIPELINE_DETAILS`。 |
| `PUT` | `/api/v1/pipelines/{id}` | 同 create | 200 + 定义详情 | 全量更新，成功后版本 +1；活跃 run 只允许名称/描述且阶段数组必须一致。 |
| `PATCH` | `/api/v1/pipelines/{id}` | `{enabled:boolean}` | 200 + 定义详情 | 只改新 run 启停，不取消活跃 run；缺字段 400 `INVALID_REQUEST`。 |
| `POST` | `/api/v1/pipelines/{id}/validate` | `PipelineDefinitionV2` | 200 + `{valid,formatVersion,warnings}` | 只校验，不保存、不生成 revision；写 `pipeline.validate`。 |
| `POST` | `/api/v1/pipelines/{id}/upgrade-format` | `{toVersion:2}` | 200 + `PipelineDefinitionDraft` | 仅 v1→v2，返回草稿不落库；写 `pipeline.graph.upgrade`。 |
| `POST` | `/api/v1/pipelines/{id}/copy` | `{name}` | 201 + 定义详情 | 复制阶段与配置，新定义版本和 `nextRunNo` 从 1 开始。 |
| `DELETE` | `/api/v1/pipelines/{id}` | — | 204 | 软删除；活跃 run 409，历史保留，名称仍占用。 |
| `POST` | `/api/v1/pipelines/{id}/runs` | `{triggerSource:"MANUAL",idempotencyKey?}` | 202 + `{id}`；重放 200 | 新 run 带 `Location`；活跃槽位冲突 409 + `activeRunId`；停用 409 `PIPELINE_DISABLED`。同 key 重放返回原 run（v1 无参数比较，不产生 `IDEMPOTENCY_CONFLICT`）。 |
| `GET` | `/api/v1/pipelines/{id}/runs` | `?beforeRunNo=&limit=20` | `{records:[{id,runNo,status,triggerSource,startedAtEpochMillis,endedAtEpochMillis}],nextBeforeRunNo}` | 新到旧游标历史；OBSERVER 的 `id=null`。 |
| `GET` | `/api/v1/pipelines/{id}/triggers` | — | `[{id,kind,cronExpression,timezone,enabled,nextFireAtEpochMillis,lastFiredAtEpochMillis,lastMissedAtEpochMillis,minIntervalSeconds,secretConfigured}]` | 只返回 HOOK 密钥是否已配置，绝不返回密文或明文。 |
| `POST` | `/api/v1/pipelines/{id}/triggers` | `{kind,cronExpression?,timezone?,enabled?,minIntervalSeconds?}` | 201 + `{trigger,secret?}` | 资源式创建；同 kind 已存在 409 `PIPELINE_TRIGGER_CONFLICT`。 |
| `PATCH` | `/api/v1/pipeline-triggers/{triggerId}` | `{enabled?,cronExpression?,timezone?,expectedUpdatedAtEpochMillis}` | 200 + trigger | 乐观版本校验，版本过期 409。 |
| `DELETE` | `/api/v1/pipeline-triggers/{triggerId}` | — | 204 | 删除单条触发器，不删历史 run。 |
| `PUT` | `/api/v1/pipelines/{id}/triggers/cron` | `{cronExpression,timezone,enabled,minIntervalSeconds?}` | 200 + trigger | 五段 cron、IANA 时区；多实例按数据库 claim 认领，错过窗口只记一次 `MISSED`。 |
| `DELETE` | `/api/v1/pipelines/{id}/triggers/cron` | — | 204 | 删除定时触发。 |
| `PUT` | `/api/v1/pipelines/{id}/triggers/hook` | `{enabled,minIntervalSeconds?}` | 200 + `{trigger,secret?}` | 首次创建返回一次性 `secret`，之后只返回 `secretConfigured`。 |
| `POST` | `/api/v1/pipelines/{id}/triggers/hook/rotate-secret` | — | 200 + `{trigger,secret}` | 返回一次性新密钥，旧密钥立即失效。 |
| `DELETE` | `/api/v1/pipelines/{id}/triggers/hook` | — | 204 | 删除 webhook 触发。 |
| `POST` | `/api/v1/pipeline-hooks/{hookId}` | 任意（参与签名） | 202/200 + `{id}` | 公开无会话入口。头 `X-LightningPom-Timestamp`、`X-LightningPom-Signature: sha256=<hex>`、`X-LightningPom-Event-Id`；签名 `HMAC-SHA256(secret,timestamp + "." + body)`；5 分钟窗口，持久 replay 去重；无签名/过期/重放 401，限流 429。 |
| `GET` | `/api/v1/pipeline-runs` | `?definitionId=&status=&from=&to=&current=&size=` | 分页 `{records,total,size,current,pages}` | `READ_PIPELINES`；OBSERVER 只返回脱敏摘要（无 run id）；`from/to` 按创建时间。 |
| `GET` | `/api/v1/pipeline-runs/{runId}` | — | 运行详情 | 定义软删除后仍可读；`PAUSED` 表示等待审批。 |
| `GET` | `/api/v1/pipeline-runs/{runId}/stages` | — | `[{stageRunId,stageKey,attempt,targetKey,targetKind,targetId,status,configVersion,configJson,resolvedConfigJson,upstreamStageRunId,buildRunId,releaseBatchId,releaseBatchIds,scriptRunId,commandRunId,notificationDeliveryId,runnerId,reason,errorCode,errorMessage,cancelRequestedAtEpochMillis,cancelAckResult,cancelAckAtEpochMillis,startedAtEpochMillis,endedAtEpochMillis,notificationStatus,notificationAttempts,notificationLastError,approval}]` | fan-out 同时返回父阶段和逐 agent 子阶段；v2 RELEASE 的 `releaseBatchIds` 顺序同 `upstreamStageKeys`。 |
| `GET` | `/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/logs` | `?afterSeq=1&limit=200` | `{entries:[{seq,stream,text}],nextSeq,done,truncated}` | SCRIPT 二期采集 stdout/stderr；空页 `nextSeq=afterSeq`，客户端原样回传。 |
| `POST` | `/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/approve` | `{comment?}` | 200 + approval | 只有配置审批人且具 `APPROVE_PIPELINES` 可决定；非 pending 409 `APPROVAL_NOT_PENDING`，非审批人 403 `APPROVAL_DENIED`。 |
| `POST` | `/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/reject` | `{comment?}` | 200 + approval | 拒绝后 stage `FAILED/APPROVAL_REJECTED`、run `FAILED`，不受 `failure_policy` 影响。 |
| `GET` | `/api/v1/pipeline-runs/{runId}/artifacts` | — | 产物根索引 | `status=AVAILABLE/EXPIRED`，过期不删历史。 |
| `GET` | `/api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/manifest` | `?afterPath=&limit=100` | `{entries:[{name,kind,sizeBytes}],nextAfterPath,hasMore}` | 分页读取 runner 的 `manifest.txt`。 |
| `GET` | `/api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/download` | `?path=` | 200 二进制 / 410 | 路径必须属于该 run 的 manifest 与产物根；过期 410 `ARTIFACT_EXPIRED`。 |
| `POST` | `/api/v1/pipeline-runs/{runId}/cancel` | — | 202/200 + `{outcome,runId,status,cancelRequestedAtEpochMillis}` | `ACCEPTED/CANCELLING/ALREADY_TERMINAL`；只有干净 ACK 才落 `CANCELLED`。 |
| `POST` | `/api/v1/pipeline-runs/{runId}/rerun` | `{useCurrentDefinition?:false,idempotencyKey?}` | 202 + `{id}` | 默认原快照；非终态 409。 |
| `GET` | `/api/v1/pipeline-templates` | `?name=&current=1&size=20` | 模板分页 | 只返回当前租户模板。 |
| `POST` | `/api/v1/pipeline-templates` | `{name,description?,stages:[SaveStage]}` | 201 + 模板 | 阶段重跑 FR-5 引用校验，`templateVersion=1`。 |
| `GET` | `/api/v1/pipeline-templates/{templateId}` | — | 模板详情 | `READ_PIPELINE_DETAILS`。 |
| `PUT` | `/api/v1/pipeline-templates/{templateId}` | `{expectedVersion,name,description?,stages}` | 200 + 模板 | 乐观版本匹配，成功后 `templateVersion+1`。 |
| `DELETE` | `/api/v1/pipeline-templates/{templateId}` | — | 204 | 软删除，名称继续占用。 |
| `POST` | `/api/v1/pipelines/{id}/templates` | `{name,description?}` | 201 + `{id}` | 将当前定义保存为租户内模板。 |
| `POST` | `/api/v1/pipeline-templates/{templateId}/instantiate` | `{name,description?,enabled?}` | 201 + `{id}` | 重新校验引用并创建新定义，不继承运行历史。 |

`SaveStage = {stageKey,kind,positionIndex,configVersion?,config,failurePolicy?,runIf?,timeoutSeconds?,enabled?,parallelGroup?}`。`kind` 为 `BUILD/SCRIPT/RELEASE/NOTIFY/APPROVAL`。BUILD 用 `{buildConfigId}`；SCRIPT v1 用 `{scriptId,agentId,variables?,secretRefs?,environment?}` 或 fan-out `{scriptId,agentIds:[...],variables?,secretRefs?,environment?}`，二者互斥，agentIds 1–100 个；RELEASE v1 用 `{upstreamStageKey,targets:[{agentId,rootId,path,replaceExisting}],preScriptId?,postScriptId?}`，v2 用 `{upstreamStageKeys:[1–4 个],targets:[{agentId,rootId,path,replaceExisting,upstreamStageKey?}],preScriptId?,postScriptId?}`；NOTIFY 用 `{channelId,templateId,variables?}`；APPROVAL 用 `{approverIds:[1–20 个],timeoutSeconds:1–86400,timeoutAction:"FAIL"}`，阶段 `timeoutSeconds` 必须一致。`parallelGroup` 匹配 `[a-z][a-z0-9_-]{0,63}`，同组连续、2–4 个，APPROVAL 与 finalizer 不得入组。

run 状态为 `QUEUED/RUNNING/PAUSED/SUCCEEDED/FAILED/CANCELLED/PARTIAL/ABNORMAL`。并行组内阶段同时启动，全部终态后越过 barrier；组内失败不取消同组其他阶段，`STOP` 只阻断后续 `ON_SUCCESS`。SCRIPT fan-out 的父 `target_key=''` 只汇总，子阶段逐 agent 持有 `script_run_id`、日志和取消 ACK。RELEASE v2 为每个上游创建一个绑定单个 `build_run` 的发布批次，并按批次汇总。`UP_TO_DATE` 映射 stage `SKIPPED + reason=UP_TO_DATE`；NOTIFY 投递 `DEAD` 不写 stage `FAILED`，默认不影响 run。

取消使用 `BUILD_CANCEL/COMMAND_ABORT` 的相关 token，并由 `STAGE_EXIT_ACK` 确认进程树退出。超时、`UNREACHABLE` 或后代未退出时落 `ABNORMAL`；runner 重连双向对账，迟到 ACK 只补确认字段与审计，不改已收敛终态。日志按 256 KiB 分块、默认保留 30 天；产物按构建配置保留，索引长期保留。

流水线拒绝统一使用 `{error,code}` 信封：`PIPELINE_NOT_FOUND`(404，含跨租户与软删除)、`NAME_TAKEN`(409)、`PIPELINE_CONFLICT`(409，带 `activeRunId`)、`PIPELINE_DISABLED`(409)、`RUN_NOT_CANCELLABLE`(409)、`STAGE_REF_INVALID`(400)、`LOG_CURSOR_INVALID`(400)、`ARTIFACT_EXPIRED`(410)、`APPROVAL_NOT_PENDING`(409)、`APPROVAL_DENIED`(403)、`PIPELINE_HOOK_REPLAY`(401)、`PIPELINE_HOOK_RATE_LIMITED`(429)、`INVALID_REQUEST`(400)、`UNREADABLE_BODY`(400)；权限拒绝沿用 `FORBIDDEN`(403)。`UPSTREAM_NOT_BUILT`、`REFERENCE_GONE` 与 `STAGE_CONFIG_INVALID` 是 stage `errorCode`，不是 HTTP 错误码。

### 流水线（三期：3A–3E.3 已交付）

三期把流水线升级为声明式编排引擎：任意无环 DAG、条件/汇聚、矩阵/受控循环、子流水线、同/跨租户链、持久重试、并发队列/资源锁/配额、分支 quorum 审批、图编辑器与企业授权。**3A.1 已实现定义 v2、图/表达式校验、JDBC、模板/复制、`validate` 与 `upgrade-format`；3A.2 已实现 V129、ALL DAG 执行、条件、失败策略、持久重试/超时、finalizer、PIPELINE 审批、阶段并发队列、取消/恢复、运行图及暂停/恢复/整 run 重试；3B.1 已实现 V130/V131、SYNC/ASYNC 子流水线、lineage、显式参数/输出/产物映射、不可变 revision/restore、24 小时 simulate 和无副作用 dryRun；3B.2 已实现同租户链、事务 outbox、幂等派发与链事件；3C 已实现 ANY/QUORUM 短路、矩阵/动态扇出、FOR_EACH/WHILE、BRANCH quorum 逐人投票、V133 人工单阶段/实例重试。** 3D 已交付图编辑器、运行图、版本 diff、模板库与导入导出；3E.1/3E.2 已交付跨租户授权与模板共享；3E.3 已交付统一队列、资源锁、租户/全局配额、人工放行、企业审计与运营指标。未实现的控制器路由不进入机器契约基线。v1/二期继续使用上一节路由，v2 路由在本节定义。

`lightningpom.pipeline.orchestration.enabled` 与 `lightningpom.pipeline.dag.enabled` 默认均为 `false`；关闭时拒绝保存/触发 v2。3A.2 起在两者打开后执行 v2，条件另受 `lightningpom.pipeline.conditions.enabled` 控制；子流水线另受 `lightningpom.pipeline.subpipelines.enabled=false` 控制，ANY/QUORUM 与 BRANCH quorum 另受 `lightningpom.pipeline.joins.enabled=false` 控制，矩阵/循环分别受 `matrix.enabled=false` 与 `loops.enabled=false` 控制。RELEASE 自动重试要求每个目标显式声明 `replaceExisting=true`，否则拒绝保存。

| 方法 | 路径 | 权限 | 请求 → 响应 | 说明 |
|---|---|---|---|---|
| POST | `/api/v1/pipelines` | `MANAGE_PIPELINES` | `PipelineDefinitionV2` → 201 定义 | `formatVersion=2` 显式启用； stages 1–100 |
| GET | `/api/v1/pipelines/{id}` | `READ_PIPELINE_DETAILS` | — → 定义 | 含 parameters/concurrency/stages/revision/graphEditorEnabled |
| PUT | `/api/v1/pipelines/{id}` | `MANAGE_PIPELINES` | `PipelineDefinitionV2` → 200 | v2 全量保存；活跃 run 仅名称/描述 |
| POST | `/api/v1/pipelines/{id}/validate` | `MANAGE_PIPELINES` | 定义 → `ValidationResult` | 只校验不保存 |
| POST | `/api/v1/pipelines/{id}/upgrade-format` | `MANAGE_PIPELINES` | `{toVersion:2}` → 草稿 | 仅 v1→v2，不落库 |
| POST | `/api/v1/pipelines/{id}/copy` | `MANAGE_PIPELINES` | `{name}` → 201 定义 | 复制格式、依赖、参数与并发配置 |
| `POST` | `/api/v1/pipelines/{id}/simulate` | `MANAGE_PIPELINES` | `{parameters?,statuses?,outputs?,dryRun?}` → `SimulationResult` | 返回拓扑/波次/关键路径/并发与实例预测；结果保存 24h，不创建 run |
| `GET` | `/api/v1/pipelines/{id}/revisions` | `READ_PIPELINE_DETAILS` | `?current=&size=&beforeVersion=` → revision 列表 | 不可变版本 |
| `GET` | `/api/v1/pipelines/{id}/revisions/{version}` | `READ_PIPELINE_DETAILS` | — → `PipelineRevisionView` | 完整定义与 changeSummary |
| `POST` | `/api/v1/pipelines/{id}/revisions/{version}/restore` | `MANAGE_PIPELINES` | `{name?,changeSummary?}` → 201 新版本 | 不覆盖历史 |
| `GET` | `/api/v1/pipelines/{id}/export` | `READ_PIPELINE_DETAILS` | `?format=json\|yaml` → 文件 | 不含 secret 明文 |
| `POST` | `/api/v1/pipelines/import` | `MANAGE_PIPELINES` | multipart → 201 draft | ≤4 MiB，默认不启用 |
| GET | `/api/v1/pipelines/{id}/triggers` | `READ_PIPELINE_DETAILS` | — → `[PipelineTriggerView]` | 不返回 hook secret |
| POST | `/api/v1/pipelines/{id}/triggers` | `MANAGE_PIPELINE_TRIGGERS` | `{kind,cronExpression?,timezone?,enabled?}` → 201 | v2 资源式创建 |
| PATCH/DELETE | `/api/v1/pipeline-triggers/{triggerId}` | `MANAGE_PIPELINE_TRIGGERS` | `{enabled?,cronExpression?,timezone?}` → 200/204 | 乐观版本校验 |
| POST | `/api/v1/pipelines/{id}/runs` | `RUN_PIPELINES` | `{parameters?,idempotencyKey?,priority?,dryRun?}` → 202 `{id}` | 幂等重放 200；v2 QUEUED 不占活跃槽；dryRun 创建 `DRY_RUN` run，阶段全部 `SKIPPED/DRY_RUN`，不产生外部副作用 |
| GET | `/api/v1/pipeline-runs` | `READ_PIPELINES` | `?definitionId=&status=&from=&to=&current=&size=` → 分页 | OBSERVER 脱敏摘要 |
| GET | `/api/v1/pipeline-runs/{runId}` | `READ_PIPELINE_DETAILS` | — → `PipelineRunView` 或跨租户 `CrossTenantRunView` | 本地详情含 lineage/queue/executionMode；跨租户摘要只含状态/错误/时间/`outputsAllowed`/授权 outputs，需双边 `READ_STATUS`，outputs 另需 `READ_OUTPUT` |
| `GET` | `/api/v1/pipeline-runs/{runId}/graph` | `READ_PIPELINE_DETAILS` | — → `PipelineGraphView` | 节点/边/实例/attempt/耗时/条件与 join 结果/队列/子 run/阻塞原因/输出；跨租户节点新增 `subRunTenantId/subRunDefinitionId`，无双边 `READ_STATUS` 时不返回子 run 身份，回传失败显示 `SUBPIPELINE_CALLBACK_FAILED` |
| GET | `/api/v1/pipeline-runs/{runId}/stages` | `READ_PIPELINE_DETAILS` | `?stageKey=&includeAttempts=` → `[StageInstanceView]` | v2 返回父/实例聚合与 attempt 行，含 `instanceKey/instanceIndex/matrixValuesJson/aggregateStageRunId/parentStageRunId` |
| GET | `/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/logs` | `READ_PIPELINE_DETAILS` | `?attempt=&afterSeq=&limit=` → `LogPage` | 默认当前 attempt |
| GET | `/api/v1/pipeline-runs/{runId}/artifacts` | `READ_PIPELINE_DETAILS` | `?stageRunId=&attempt=` → 产物根列表 | 跨租户需 `READ_ARTIFACT` |
| POST | `/api/v1/pipeline-runs/{runId}/cancel` | `CANCEL_PIPELINES` | — → 202/200 | v2 显式 `CANCELLING` |
| `POST` | `/api/v1/pipeline-runs/{runId}/retry` | `RUN_PIPELINES` | `{useCurrentDefinition?,idempotencyKey?}` → 202 `{id}` | 创建新根 run |
| `POST` | `/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/retry` | `MANAGE_PIPELINES` | `{instanceKey?,targetKey?,idempotencyKey}` → 202 `{runId,stageRunId,attempt}` | 人工重置终态聚合阶段/实例及传递后代；V133 幂等请求保留旧 attempt，活跃后代拒绝 |
| `POST` | `/api/v1/pipeline-runs/{runId}/pause` | `RUN_PIPELINES` | `{reason}` → 200 `PipelineRunView` | 仅 RUNNING；人工暂停不占执行租约 |
| `POST` | `/api/v1/pipeline-runs/{runId}/resume` | `RUN_PIPELINES` | — → 200 `PipelineRunView` | 仅人工 PAUSED；不绕过审批 |
| `POST` | `/api/v1/pipeline-runs/{runId}/approvals/{approvalId}/approve` | `APPROVE_PIPELINES` | `{comment?}` → 200 approval | 校验审批人快照，重复投票幂等 |
| `POST` | `/api/v1/pipeline-runs/{runId}/approvals/{approvalId}/reject` | `APPROVE_PIPELINES` | `{comment?}` → 200 approval | 拒绝后 run FAILED |
| `GET` | `/api/v1/pipelines/{id}/chains` | `READ_PIPELINE_DETAILS` | 分页 → `ChainView` | 3B.2 仅同租户；跨租户 grant 由 3E.1 交付 |
| `POST` | `/api/v1/pipelines/{id}/chains` | `MANAGE_PIPELINE_CHAINS` | `SaveChain` → 201 `ChainView` | 同租户边；保存时校验环、上下限与载荷 |
| `PATCH` | `/api/v1/pipeline-chains/{chainId}` | `MANAGE_PIPELINE_CHAINS` | `SaveChain` → 200 | 重跑环/上下限/载荷校验；`whenExpression=""` 清除条件 |
| `DELETE` | `/api/v1/pipeline-chains/{chainId}` | `MANAGE_PIPELINE_CHAINS` | — → 204 | 软删除保留事件历史 |
| `GET` | `/api/v1/pipeline-runs/{runId}/chain-events` | `READ_PIPELINE_DETAILS` | 分页 → `ChainEventView` | 含 reason/downstreamRunId |
| `GET` | `/api/v1/pipeline-chains/{chainId}/events` | `READ_PIPELINE_DETAILS` | 分页 → `ChainEventView` | 按链读取最近派发事件 |
| `GET` | `/api/v1/pipeline-grants` | `MANAGE_PIPELINE_GRANTS` | `?direction=&counterpartyTenantId=` → 分页 `GrantView` | 只返回当前租户镜像；对端不暴露详情 |
| `POST` | `/api/v1/pipeline-grants` | `MANAGE_PIPELINE_GRANTS` | `GrantCreate` → 201 `GrantView` | INBOUND 申请或 OUTBOUND 授权；scope 固定 6 枚举 |
| `POST` | `/api/v1/pipeline-grants/{grantId}/approve` | `MANAGE_PIPELINE_GRANTS` | `{comment?}` → 200 `GrantView` | 对方租户批准并生成镜像；双方各写审计；重复批准幂等 |
| `POST` | `/api/v1/pipeline-grants/{grantId}/revoke` | `MANAGE_PIPELINE_GRANTS` | `{reason}` → 200 `GrantView` | 双边停用镜像，阻止未来触发；已创建 run 不受影响 |
| `GET` | `/api/v1/cross-tenant-invites/mine` | `MANAGE_PIPELINE_GRANTS` | `current`, `size` → 200 `IssuedInviteView` 分页 | 本租户发出的邀请名册；只有类型/状态/次数/时间，不含明文与对端标识 |
| `POST` | `/api/v1/cross-tenant-invites` | `MANAGE_PIPELINE_GRANTS` | `{inviteType, resourceId, offeredSide?, maxUses?, expiresAtEpochMillis?}` → 201 `{id, token, expiresAtEpochMillis}` | 发起方生成邀请码；明文只出现一次，库里只存 SHA-256 hex |
| `POST` | `/api/v1/cross-tenant-invites/preview` | `MANAGE_PIPELINE_GRANTS` | `{token}` → `{inviteType, issuerTenantName, remoteResourceName, remoteSide?, expiresAtEpochMillis}` | 脱敏预览：不返回对端租户/资源 id；每用户+租户限流 |
| `POST` | `/api/v1/cross-tenant-invites/redeem` | `MANAGE_PIPELINE_GRANTS` | `{token, localDefinitionId?}` → `{kind, grantId?, shareId?, counterpartyTenantId, counterpartyTenantName}` | 条件更新原子核销并创建 grant/share；拒绝同租户自领；双边审计 |
| `POST` | `/api/v1/cross-tenant-invites/{id}/revoke` | `MANAGE_PIPELINE_GRANTS` | — → 204 | 仅发起方可撤销；幂等 |
| GET/POST | `/api/v1/pipeline-templates` | `READ_PIPELINE_DETAILS` / `MANAGE_PIPELINE_TEMPLATES` | 分页 / `TemplateDefinition` → 200/201 | 含已批准共享 |
| GET/PUT/DELETE | `/api/v1/pipeline-templates/{id}` | `READ_PIPELINE_DETAILS` / `MANAGE_PIPELINE_TEMPLATES` | — / `{expectedVersion,...}` → 200/204 | 跨租户只返回可移植视图 |
| POST | `/api/v1/pipeline-templates/{id}/shares` | `MANAGE_PIPELINE_TEMPLATES` | `{granteeTenantId,scopes,expiresAtEpochMillis?}` → 201 | 默认关闭 |
| GET | `/api/v1/pipeline-template-shares` | `MANAGE_PIPELINE_TEMPLATES` | `?direction=&state=` → 分页 | 发出/收到 |
| POST | `/api/v1/pipeline-template-shares/{shareId}/approve` | `MANAGE_PIPELINE_TEMPLATES` | `{comment?}` → 200 | 接收方管理员批准 |
| `POST` | `/api/v1/pipeline-template-shares/{shareId}/revoke` | `MANAGE_PIPELINE_TEMPLATES` | `{reason}` → 200 | 阻止未来实例化 |
| POST | `/api/v1/pipeline-templates/{id}/instantiate` | `MANAGE_PIPELINE_TEMPLATES` | `{name,resourceBindings,parameterValues?}` → 201 | 绑定本租户资源与 secret 引用 |
| `GET` | `/api/v1/pipeline-admin/limits` | `MANAGE_PIPELINE_QUOTA` | 分页 → `ConcurrencyPolicyView` | 平台管理员 |
| `PUT` | `/api/v1/pipeline-admin/limits` | `MANAGE_PIPELINE_QUOTA` | `ConcurrencyPolicy` → 200 | 平台管理员，乐观版本 |
| `GET` | `/api/v1/pipeline-admin/queue` | `MANAGE_PIPELINE_QUOTA` | 分页 → `QueueItemView` | run/stage 准入队列 |
| `POST` | `/api/v1/pipeline-admin/queue/{queueItemId}/admit` | `MANAGE_PIPELINE_QUOTA` | `{reason}` → 200 | CAS 放行 |
| `POST` | `/api/v1/pipeline-admin/queue/{queueItemId}/expire` | `MANAGE_PIPELINE_QUOTA` | `{reason}` → 200 | CAS 过期 |

`PipelineDefinitionV2` 在二期 `SaveStage` 上增加 `dependsOn/when/join/retry/matrix/repeat/pipeline/outputs/concurrencyKey/approval`，并增加定义级 `parameters/concurrency/defaultFailurePolicy/runTimeoutSeconds/maxParallelStages/maxParallelInstances`。v2 不得使用 `parallelGroup`。`SaveChain.parameterMapping` 只接受上游参数/输出/系统事实的只读引用；跨租户 grant scope 限定为 `TRIGGER/CALL/READ_STATUS/READ_OUTPUT/READ_ARTIFACT/READ_LOG`。

3B.2 的链仅限同租户：`onStatus` 默认 `SUCCEEDED`，`onBusy` 默认 `SKIP`，`queueTtlSeconds` 默认 3600；上游终态在同事务写 outbox 与 `chain_enqueued_at`，下游幂等键为 `chain:<eventId>`。忙时 `SKIP` 记 `DOWNSTREAM_ACTIVE`，`QUEUE` 创建受 TTL 约束的 v2 排队 run；每上游最多 8 条出边、每下游最多 32 条入边、每下游最多 100 个排队 run，链深最多 16。事件过期记 `CHAIN_STALE`，深度或 lineage 环命中记 `CHAIN_DEPTH_EXCEEDED/CHAIN_CYCLE`，载荷无效记 `CHAIN_PAYLOAD_INVALID`。跨租户模板共享由 3E.2 交付；统一队列、资源锁、租户/全局配额与人工放行由 3E.3 交付。

跨租户读取沿用现有 run/日志/产物路由，但必须先通过双边 grant 的 `READ_STATUS/READ_OUTPUT/READ_LOG/READ_ARTIFACT` scope；run 详情只返回 `CrossTenantRunView`（状态、原因、时间与显式授权的输出），不返回定义快照。日志仅开放 BUILD/SCRIPT/RELEASE/NOTIFY 白名单并脱敏；每次读取写 `pipeline.grant.read`。

v2 run 状态增加 `CANCELLING`；stage 增加 `PENDING`。终态优先级为 `ABNORMAL > FAILED > PARTIAL > CANCELLED > SUCCEEDED`。`dryRun=true` 已交付：目标为 `SUCCEEDED + executionMode=DRY_RUN`，所有阶段 `SKIPPED/DRY_RUN`，不执行外部副作用、不创建子 run、不写链事件。审批视图返回逐人 `votes`；BRANCH quorum 只在 `joins.enabled=true` 时开放。新错误码包括 `PIPELINE_GRAPH_INVALID`(422)、`PIPELINE_FORMAT_UNSUPPORTED`(409)、`PIPELINE_DAG_DISABLED`(409)、`PIPELINE_CONDITION_INVALID`(422)、`PIPELINE_LIMIT_EXCEEDED`(422)、`PIPELINE_CHAIN_CONFLICT`(409)、`PIPELINE_CHAIN_CYCLE`(409)、`PIPELINE_CHAIN_INVALID`(422)、`PIPELINE_CHAIN_LIMIT`(409)、`PIPELINE_CHAIN_DISABLED`(409)、`PIPELINE_QUEUE_FULL`(409)、`PIPELINE_CONCURRENCY_LIMIT`(409)、`PIPELINE_GRANT_REQUIRED|EXPIRED`(403)、`PIPELINE_TEMPLATE_BINDING_INVALID`(422)、`PIPELINE_STAGE_NOT_RETRYABLE`(409)、`PIPELINE_IDEMPOTENCY_CONFLICT`(409)。同 key 但参数不同返回 `PIPELINE_IDEMPOTENCY_CONFLICT`；v1 重放不做参数比较，始终返回原 run，不产生 `IDEMPOTENCY_CONFLICT`。完整字段与迁移见流水线需求文档 §17.9–§17.10。

### 构建（runner 注册）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/runner/enrollment` | `{code, publicKey, runnerVersion}` | 201 + `{runnerId}` | 构建执行器用同一枚一次性代码入列：与 agent 的注册同形（无会话、无 CSRF、拒绝语不区分未铸/已花/过期，统一 401），区别只在落库的 kind——本路由建的是 RUNNER 行，不出现在机器名册里。publicKey 必须是规范 Ed25519 X.509 SPKI 的 hex，大小写等价，非法 key 返回 400 `INVALID_AGENT_PUBLIC_KEY` 且不兑换代码；`runnerVersion` ≤32 字。 |

入列写审计链（`build.runner.register`，V48），detail 记 name 与代码摘要；此后 runner 的会话与 agent 同一握手，但握手之后只答心跳。

### 构建（仓库凭据）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/git-repositories` | `{kind?, url?, username?, password?, privateKey?, svnUrl?, svnUsername?, svnTrustAnchor?, svnDepth?}` | 201 + `{id,kind,url,svnUrl,username,svnUsername,svnTrustAnchor,svnDepth,createdBy,createdAtEpochMillis}` | 登记一条可克隆的仓库凭据。`kind` 缺省 `GIT`；`GIT` 用 `url`/`username`，`SVN` 用 `svnUrl`/`svnUsername`，两套字段不能混填。git URL 只收 https 与两种 ssh 写法；SVN URL 只收 http/https/svn/svn+ssh，**都不带凭据**（user:pass@… 400），host 归一小写。`password` 与 `privateKey` 恰给一个（两种协议共用同一信封），都进 AES-GCM 信封，**响应里没有**。SVN 的 `svnTrustAnchor` 可选，最多 8192 字符，只记录；`svnDepth` 可选（`empty`/`files`/`immediates`/`infinity`，缺省即 `infinity`）；租户内同一 URL（按 kind 各自的唯一索引）重复 409 `NAME_TAKEN`。只给 OWNER（`MANAGE_BUILD_REPOSITORY`）。 |
| `GET /api/v1/git-repositories` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id,kind,url,svnUrl,username,svnUsername,svnTrustAnchor,svnDepth,createdBy,createdAtEpochMillis}], total, size, current, pages}` | 列本租户的仓库，按 kind/URL 排序；GIT 行 `svnUrl` 为 null，SVN 行 `url` 为 null；不回读 secret。授到 `READ_BUILDS`（OWNER+OPERATOR）。 |
| `DELETE /api/v1/git-repositories/{id}` | — | 204 | 忘记一行，两种 kind 同一条路由；未知 id 404 `NOT_FOUND`，只给 OWNER。 |

建/删都入审计链（`build.repository.create`/`build.repository.delete`，V47），detail 只记 url 与 username；secret 永不入链。

### Docker（交互式 exec）

REST 轮询版：没有 WebSocket。`POST` 打开一条会话并回答 `execId`，客户端用 `after` 增量读输出；输入、关 stdin 与取消是另外三条写路由。打开时写一条 `docker.exec` 审计（detail 只有容器、用户与 argv 摘要，**输入与输出都不入链**）。五条都授到 `MANAGE_DOCKER`（OWNER+OPERATOR；OBSERVER 403），未知 id 或不属于这台机器/这个容器的 id 都是 404 `NOT_FOUND`。会话与它的输出在本实例内存里；完成态保留一小时，别的实例答 404。

| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/exec` | `{command:[...], user?}` | 202 + `{execId}` | `command` 是 argv（不是 shell 字符串；最多 64 项、每项 4096 字、合计 16000 字），`user` 省略表示容器自己的用户。202 只说已开始；`409 DOCKER_NOT_SUPPORTED` / `502 DOCKER_FAILED` / `504 DOCKER_TIMEOUT` / `503` 与其它 Docker 路由同义，argv/用户越界 400 `INVALID_REQUEST`。 |
| `GET /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}` | `?after=0` | `{chunks:[{seq,stream,text}], exitCode?, failed?, running}` | **轮询**：`seq` 在一次会话内从 1 递增且不回退；`after=N` 只回 `seq>N` 的块，所以客户端把最后读到的 `seq` 带回来即可增量追赶，断线重发同一请求不会重读整份输出。`stream` 是 `STDOUT`/`STDERR`；`running=true` 时会话还活着，`exitCode` 只在进程退出后出现（`-1` 表示引擎已读不到退出码），`failed` 只在失败/取消后出现。**客户端自己读得太慢**会让平台以 `failed=SLOW_CONSUMER` 结束会话并关掉机器那端；缓冲上界是 2000 块或 1 MiB，先到哪个算哪个。`running=false` 后读到最后一块即可停。 |
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/input` | `{text}` | 204 | 写到进程 stdin 的 UTF-8 文本，上限 16000 字；转义序列（编辑器、方向键）允许。会话已结束时仍 204，但输入被丢弃——进程刚好退出不是调用方的错。 |
| `POST /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/close` | — | 204 | **只关 stdin**（等价于终端的 EOF），不结束进程：读到 EOF 再输出答案的程序需要这一条。结束进程用 `DELETE`。幂等。 |
| `DELETE /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}` | — | 204 | 取消会话：平台停掉进程并释放句柄；这条之后读视图立即得到 `running=false, failed=CANCELLED`。已经结束的会话仍回 204（幂等）。 |

输入、关 stdin 与取消都不写审计链；只有打开那一条写 `docker.exec`。输出与输入都不入链，这是 exec 设计里明写的边界。

### 脚本库
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/scripts` | `{name, description?, body, kind?, defaultArgs?}` | 201 + `ScriptView = {id, name, description, body, kind, defaultArgs, createdAtEpochMillis, createdBy, updatedAtEpochMillis, updatedBy}` | 正文按写原样存储；`kind` 省略时是 `SHELL`，`SHELL` 交给 `sh -c`，`ARGV` 的 `body` 一行一个参数、空行 400、不经过 shell。`body` 上限 65536 字，超了在任何写之前拒；租户内重名 409 |
| `GET /api/v1/scripts` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[ScriptView], total, size, current, pages}` | 只有当前租户的；OBSERVER 可读 |
| `GET /api/v1/scripts/{id}` | — | `ScriptView` | 另一个租户的 id 与不存在的 id 同形：404 `NOT_FOUND` |
| `PUT /api/v1/scripts/{id}` | 同上 + `expectedUpdatedAtEpochMillis` | 200 + `ScriptView` | 快照不匹配 409；改名撞名 409。创建事实（`createdAtEpochMillis`/`createdBy`）不随更新变 |
| `DELETE /api/v1/scripts/{id}` | — | `{id, deleted}` | 行消失、链保留删除；第二次删除 `deleted=false` |
| `POST /api/v1/scripts/{id}/run` | `{agentId, variables?, secretRefs?, timeoutMillis?}` | 202 + `CommandRunAccepted = {runId}` | **异步**：正文展开与凭据解密在请求线程完成，等待机器在后台；用 `GET .../runs/{runId}` 轮询。`SHELL` 走 `sh -c`，`ARGV` 按向量派发、不经过 shell。未提供的占位符 400 并点名缺哪个；`secretRefs` 是占位名→资产 id，只注口令型资产，明文不落库不入链。`timeoutMillis` 省略时 60000、上限 600000。超时是终态 `TIMED_OUT`，结果丢失是 `FAILED` + `RESULT_LOST` |
| `GET /api/v1/scripts/{id}/runs/{runId}` | `?after=0&limit=100` | `CommandRunView` | 读这个脚本的某次运行；runId 属于别的脚本是 404。脚本历史 `GET .../runs` 在分发结束时追加一行 |
| `GET /api/v1/scripts/{id}/runs` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{id, agentId, commandId, actor, startedAtEpochMillis, exitCode?, status}], total, size, current, pages}` | 新到旧；授到 OBSERVER；另一个租户的脚本 404。`commandId` 就是中止与指令查询那两条路由认的 id |
| `POST /api/v1/scripts/{id}/triggers` | `{name, agentId, variables?, minIntervalSeconds?, expiresAtEpochMillis?}` | 201 + `{trigger: ScriptTriggerView, token}` | 公开触发器的创建。**令牌只在这里出现一次**：行里存 SHA-256 与 8 字符前缀。`variables` 是创建时固定的参数（≤32 个，值 ≤2048 字），**没有 `secretRefs`**——公开入口不收凭据。`minIntervalSeconds` 省略时 60、0 表示不限、上限 86400；`expiresAtEpochMillis` 省略不过期、必须是未来。同一脚本内重名 409 `NAME_TAKEN`；目标机器必须在本租户。授到 `MANAGE_SCRIPTS` |
| `GET /api/v1/scripts/{id}/triggers` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[ScriptTriggerView], total, size, current, pages}` | `ScriptTriggerView = {id, name, tokenPrefix, agentId, variables, minIntervalSeconds, expiresAtEpochMillis?, revokedAtEpochMillis?, lastUsedAtEpochMillis?, createdAtEpochMillis, createdBy, state}`；`state` 是 `ACTIVE`/`REVOKED`/`EXPIRED`，`variables` 是数量。**永远不回令牌**。授到 `MANAGE_SCRIPTS`：前缀是凭据元数据，OBSERVER 不可读 |
| `DELETE /api/v1/scripts/{id}/triggers/{triggerId}` | — | `{id, revoked}` | 撤销写时间戳不是删行；第二次调用 `revoked=false`。撤销后公开调用回 401。授到 `MANAGE_SCRIPTS` |
| `POST /api/v1/script-triggers/run` | **无请求体**（`Authorization: Bearer st_…`） | 202 + `{scriptId, agentId, runId}` | **公开入口：无会话、无 CSRF**。目标与变量都是行里固定的，请求体被忽略。未知/已撤销/已过期统一 401 `SCRIPT_TRIGGER_REJECTED`（不区分原因）；创建者已无 `DISPATCH_COMMAND`（或租户暂停）403 `SCRIPT_TRIGGER_FORBIDDEN`；最小间隔内 429 `SCRIPT_TRIGGER_THROTTLED`。受理即追加 `script.trigger`（actor=`script-trigger:<id>`，不记令牌与变量值）；等待运行结果仍要用会话读 `GET .../runs/{runId}` |
| `POST /api/v1/build-configs/{configId}/triggers` | 会话 + `MANAGE_BUILDS` + 配置行范围：`{name, minIntervalSeconds?, expiresInSeconds?}` | 201 + `{trigger, token}` | **明文 token 只在此处出现一次**；行里只存 SHA-256 与 8 字符前缀。`minIntervalSeconds` 0–86400（默认 60），`expiresInSeconds` 默认 30 天。名字在同一配置内唯一（409 `BUILD_TRIGGER_NAME_TAKEN`）。 |
| `GET /api/v1/build-configs/{configId}/triggers` | 会话 + `MANAGE_BUILDS` + 配置行范围 | 200 + 列表 | 只回前缀、状态（ACTIVE/EXPIRED/REVOKED）与 epoch millis 时间，**永不回 token**。 |
| `DELETE /api/v1/build-configs/{configId}/triggers/{triggerId}` | 会话 + `MANAGE_BUILDS` + 配置行范围 | 204 | 撤销是时间戳而非删除：行留作证据，经它起的运行按 id 指回它。 |
| `POST /api/v1/build-triggers/run` | **无请求体**（`Authorization: Bearer bt_…`） | 202 + `{runId}` | **公开入口：无会话、无 CSRF**。token 只指向一个构建配置，不能按请求指定 runner 或分支。未知/已撤销/已过期统一 401 `BUILD_TRIGGER_REJECTED`；创建者已无 `MANAGE_BUILDS`（或租户暂停）403 `BUILD_TRIGGER_FORBIDDEN`；最小间隔内 429 `BUILD_TRIGGER_THROTTLED`。受理即起动一次运行，审计 actor 记 `build-trigger:<id>`（门，不是用户），动词仍是 `build.run`；token 不进链。 |
| `GET /api/v1/tenant-variables` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{key, secret, updatedAtEpochMillis, updatedBy}], total, size, current, pages}` | 租户级环境变量。**只回名字、是否密钥与最后写入人，永不回值**；授到 `OWNER`（这些值会注入本租户的脚本与构建，写一个等于改变自动化执行什么） |
| `PUT /api/v1/tenant-variables/{key}` | `{value, secret?}` | 200 + `{key, secret, updatedAtEpochMillis, updatedBy}` | 名字就是主键：重复声明是**覆盖**，不是新增；`secret` 省略为 `false`。名字必须符合脚本占位符规则（字母/数字/下划线，字母或下划线开头，≤64），否则 400。授到 `OWNER`；审计 `identity.tenant.variable.set`，detail 只记名字、是否密钥与是否覆盖 |
| `DELETE /api/v1/tenant-variables/{key}` | — | `{key, removed}` | 第二次调用 `removed=false`。授到 `OWNER`；审计 `identity.tenant.variable.delete`，detail 记名字与是否真的删掉 |


### AI 目录、租户模型与聊天（C1 / 路线 B）

平台维护全局 `ai_provider` / `ai_model` 目录（哪些模型存在即哪些可用，增删有审计）；租户只保存自己的 provider key 与模型偏好。`MANAGE_AI_PROVIDERS` 是平台管理员动作，`MANAGE_TENANT_AI_MODELS` 仅授给 OWNER，`USE_AI_CHAT` 授给三个内置角色。所有响应都不返回明文或密文 key。

| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/ai/config` | — | `AiConfigView`：`source, modelId, providerId, providerName, model, displayName, baseUrl, apiKeyMasked, tenantOverride, legacyVariablesPresent, chatAvailable, embeddingAvailable`，并兼容旧 `model/baseUrl/apiKeyMasked/tenantOverride` | 解析顺序：本租户启用且有 key 的新表模型（默认优先，其次同类型可用项）→ 旧 `AI_MODEL` / `AI_BASE_URL` / `AI_API_KEY`；两者皆无时为 `NONE`（没有部署侧默认模型；配置读取不要求 OWNER，也不产生模型调用审计）。`source` 为 `PROVIDER` / `LEGACY` / `NONE`（枚举保留 `DEPLOYMENT`，当前版本不再产生） |
| `GET /api/v1/ai/providers` | — | `AiProviderView[]`，含 `hasCredential` 与 `selectedModelCount` | 目录与当前租户凭据状态；不回 key。平台管理员或 `USE_AI_CHAT` 可读 |
| `POST /api/v1/ai/providers` | `AiProviderBody` | 201 + `AiProviderView` | 平台管理员。`providerCode` 全局唯一；`baseUrl` 必须是非空绝对 URI（≤ 500 字符），上游由操作者自定，不做部署侧准入限制 |
| `PUT /api/v1/ai/providers/{id}` | `AiProviderBody` | `AiProviderView` | 平台管理员；可启停。禁用厂商立即从普通成员可用集合移除 |
| `DELETE /api/v1/ai/providers/{id}` | — | 204 | 平台管理员。只要存在任意租户凭据或模型引用即 409，要求改为 `enabled=false`；未引用行可物理删除 |
| `PUT /api/v1/ai/providers/sort` | `{ids[]}` | 204 | 平台管理员；按完整 id 顺序保存 `sortOrder` |
| `PUT /api/v1/ai/providers/{id}/credential` | `{apiKey}` | 204 或不含 key 的凭据状态 | OWNER；AES-GCM 密封保存，读取永不回值。审计 `ai.credential.put` 只记 provider/id 与结果 |
| `DELETE /api/v1/ai/providers/{id}/credential` | — | 204 | OWNER；删除本租户 key，旧 `AI_API_KEY` 不被删除 |
| `POST /api/v1/ai/providers/{id}/check` | 可选 `{apiKey?}` | `{ok, category, detail, model}` | OWNER。传 `apiKey` 时仅用于本次探测、不落库；不传则解密已保存 key。模型优先取本租户启用模型，否则目录取首个启用模型；`category` 区分 `AUTH` / `MODEL` / `RATE_LIMIT` / `TIMEOUT` / `UNREACHABLE` / `INVALID_REQUEST`。审计不记 key |
| `GET /api/v1/ai/models` | `?providerId=&type=` | `AiModelView[]`，合并 `tenantEnabled/isDefault/paramsOverride/hasCredential/usable` | OWNER/平台管理员看到完整目录；普通成员只看到可用于 CHAT 的启用项 |
| `POST /api/v1/ai/models` | `AiModelBody` | 201 + `AiModelView` | 平台管理员；`modelType` 仅 `CHAT` / `EMBEDDING`，`modelName` 必填（≤200 字符）且以目录行为准（不再要求部署白名单）。P0 不保存推理参数 |
| `PUT /api/v1/ai/models/{id}` | `AiModelBody` | `AiModelView` | 平台管理员；可改元信息、排序与启停 |
| `DELETE /api/v1/ai/models/{id}` | — | 204 | 平台管理员。被任意 `ai_tenant_model` 引用时 409，只允许停用 |
| `PUT /api/v1/ai/models/sort` | `{ids[]}` | 204 | 平台管理员；P0 按同 provider 内完整顺序排序 |
| `PUT /api/v1/ai/models/{id}/preference` | `{enabled?, isDefault?, paramsOverride?}` | `AiModelView` | OWNER。设默认时事务内清除同租户同 `modelType` 旧默认并启用该行；`paramsOverride` P0 必须为空对象或 null |
| `POST /api/v1/ai/chat` | `{prompt?, messages[], modelId?, structured?, mcpServerIds?, datasetIds?, kbSearch?}` | `text/event-stream`：`kb_trace`/`kb_sources`（启用 C 注入时）、`run_started`/`tool_start`/`tool_result`（工具路径）、`delta` 若干片段、`done` 完整答案、`error` 稳定类别 | `USE_AI_CHAT`。`messages[]` 支持 user/assistant/system，最多 40 条、单条 8000、总计 32000 字符；旧 `prompt` 等价于一条 user 消息。不传 `modelId` 走默认与三层回退；请求不能指定 baseUrl/key。`datasetIds` 非空触发知识库自动注入（额外要求 `USE_KB_SEARCH`），把命中片段作为 system 消息置于最前；检索为空或失败只发 `kb_trace`，不使聊天失败。`kbSearch=true` 让模型可调用内置只读工具 `kb_search`（scope 限定在 `datasetIds`，空=全部 ACTIVE 数据集）；它与 `mcpServerIds`（仍最多 1 个远程 MCP）可同轮共存。`structured=true` 不能与任何工具（`mcpServerIds` 或 `kbSearch`）同用，但仅 C 注入（选了数据集、未开 `kbSearch`）时仍可用，使用严格 `{answer:string, additionalProperties:false}` schema。成功或上游失败均记 `ai.invoke`，不记 prompt/messages/key |

### MCP 服务端（B1/B2）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/mcp` | `Authorization: Bearer lpmcp.<payload>.<sig>` + JSON-RPC 2.0：`initialize` / `ping` / `tools/list` / `tools/call` | 200 + JSON-RPC `result` 或 `error`；`Accept: text/event-stream` 时以 SSE `event: message` 返回同一文档 | Streamable HTTP。令牌自证租户、客户端 id、角色（OBSERVER/OPERATOR/OWNER）、`mcp:<clientId>` actor 与过期时间，HMAC 用 `CredentialKeyring` 活动密钥签名，CSRF 豁免；过滤器按 `mcp_client` 行比对 SHA-256 与角色，撤销下一请求即 401。`initialize` 返回 `Mcp-Session-Id`（30 分钟，绑定租户+客户端），后续请求必须携带；本端点不提供 GET 服务端推送流。校验失败 401 `MCP_TOKEN_REFUSED`。令牌由 `POST /api/v1/mcp-clients` 注册签发，过期、轮换密钥或撤销行都会失效。 |
| `initialize` 结果 | — | `{protocolVersion:"2025-06-18", capabilities:{tools:{listChanged:false}}, serverInfo:{name:"lightningpom",version:"0.3.0"}}` | 客户端据此只调用本服务器声明的工具能力。`version` 由 `InstalledVersion` 从运行中的安装解析；`0.3.0` 是当前发布值。 |
| `tools/list` 结果 | — | `{tools:[{name, description, inputSchema}]}` | 共 20 个工具。**只读 12 个**：`list_assets` / `get_asset_detail` / `list_scripts` / `get_script` / `list_pipelines` / `get_pipeline_run` / `tail_stage_log` / `tail_service_log` / `list_services` / `docker_list` / `node_metrics` / `query_audit`。**受控写 5 个**：`dispatch_command` / `write_file` / `run_pipeline` / `cancel_pipeline` / `start_build`。**破坏性 3 个**：`docker_exec` / `service_action` / `release_publish`。每个 schema 都是 strict（`required` 齐备、`additionalProperties=false`）。 |
| `tools/call` 结果 | `{name, arguments}` | `{content:[{type:"text",text:"<JSON>"}], isError:false}` | 每次调用委托既有 use case，沿用其授权与行范围。只读工具直接执行；写/破坏性工具必须两步：先以 `confirm=false` 调用拿 `confirmationToken`（2 分钟、绑定工具+参数+客户端），再以 `confirm=true` + token 执行。`dispatch_command` 经 `CommandSpecFactory` → `DispatchCommandUseCase`，shadow/enforce 原样生效；`write_file` 只接受注册 root 下的相对路径。每次调用（含预览）写审计 `mcp.call`，detail 记工具名、状态、类别（read/write/destructive）与耗时；不记文件内容、环境变量值或密钥。 |

### MCP 客户端管理（B4/B5）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/mcp-clients` | `?current=1&size=20` | `{records:[{id, clientId, name, role, tokenPrefix, createdBy, createdAt, revokedAt, lastUsedAt}], total, size, current, pages}` | 只回前缀与时间，**永不回 token、哈希或密文**。授到 `MANAGE_MCP_CLIENTS`（OWNER）。 |
| `POST /api/v1/mcp-clients` | `{name, clientId, role}` | 201 + `{client, token}` | `clientId` 为 1–32 位小写字母/数字/连字符；`role` 为 `OBSERVER`/`OPERATOR`/`OWNER`。**明文 token 只在此处出现一次**；库存 SHA-256 与 AES-GCM 密文各一份，密文只供连通测试。审计 `mcp.client.create`，detail 记 name/clientId/role，不记 token。 |
| `DELETE /api/v1/mcp-clients/{id}` | — | `{id, clientId, name, role, tokenPrefix, createdBy, createdAt, revokedAt, lastUsedAt}` | 撤销是时间戳不是删行；下一请求即 401。第二次调用 400（已撤销）。审计 `mcp.client.revoke`。 |
| `POST /api/v1/mcp-clients/{id}/test` | — | `{ok, clientId, role, reason}` | 服务端解封存、验签并与行内哈希比对，不发网络请求、不回 token；已撤销返回 `ok=false, reason="revoked"`。 |

### 外部 MCP 服务（出站，P0）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/mcp-servers` | `?current=1&size=10&q=&enabled=` | `{records:[{id,name,description,transport,url,enabled,requestTimeoutMillis,hasHeaders,headerNames,createdBy,createdAt,updatedBy,updatedAt,totalToolCount,approvedToolCount,pendingToolCount,missingToolCount}], total, size, current, pages}` | 租户内配置的分页列表。授到 `MANAGE_MCP_SERVERS`（OWNER）。**只回 Header 名，绝不回 Header 值、密文或掩码值。** |
| `GET /api/v1/mcp-servers/selectable` | — | `[{id,name,description,approvedToolCount}]` | 聊天选择器；授到 `USE_EXTERNAL_MCP`（OWNER/OPERATOR）。只列启用且至少有一个可用已审核只读工具的服务，**不返回完整 URL**。 |
| `GET /api/v1/mcp-servers/{id}` | — | 单条服务视图 | 不存在与跨租户统一 404 `MCP_SERVER_NOT_FOUND`。 |
| `POST /api/v1/mcp-servers` | `{name,description,url,headers,enabled,requestTimeoutMillis}` | 201 + 服务视图 | `transport` 固定 `STREAMABLE`。`headers` 只接受字符串值对象（≤20 个、≤16 KiB），禁止 `Host`/`Content-Length`/`Cookie` 等由 HTTP 栈控制的头；Header 用 AES-GCM 加密，AAD 绑定租户与 server id。URL 必须是无 userinfo、无 query、无 fragment 的绝对 https。审计 `mcp.server.create`。 |
| `PUT /api/v1/mcp-servers/{id}` | 同上可变字段 | 200 + 服务视图 | 完整更新可变字段；`headers` 为 null 保留原值、`{}` 清空、非空对象整体替换。配置变化会退役缓存的客户端。审计 `mcp.server.update`。 |
| `DELETE /api/v1/mcp-servers/{id}` | — | 204 | 删除配置与其工具目录。审计 `mcp.server.delete`。 |
| `POST /api/v1/mcp-servers/{id}/test` | — | `{ok,category,protocolVersion,serverName,serverVersion,toolCount,message}` | 初始化与连通性测试，不改目录、不写审核。审计 `mcp.server.test`。 |
| `POST /api/v1/mcp-servers/{id}/tools/sync` | — | `{added,changed,missing,total}` | 完整 `tools/list` 发现。定义摘要变化即回到 `PENDING` 并清空审核；本轮未出现的工具置为不可调用但保留审核记录。审计 `mcp.server.test`。 |
| `GET /api/v1/mcp-servers/{id}/tools` | `?current=1&size=10&reviewStatus=&present=` | `{records:[{id,serverId,toolName,description,inputSchema,definitionJson,definitionSha256,annotations,present,reviewStatus,riskClass,approvedDefinitionSha256,approvedBy,approvedAt,lastSeenAt,createdAt,updatedAt}], total, size, current, pages}` | 工具目录分页；管理权限。 |
| `POST /api/v1/mcp-servers/{id}/tools/{toolId}/review` | `{decision,riskClass}` | 200 + 工具视图 | `toolId` 是本地目录 UUID，不是远程工具名。批准必须 `decision=APPROVED` 且 `riskClass=READ_ONLY`；`WRITE` 在 P0 拒绝。审计 `mcp.server_tool.review`。 |

### 知识库（C2）
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/kb/datasets` | `?status=ACTIVE\|ARCHIVED` | `DatasetView[]` | 数据集列表；未指定 `status` 时默认只返回 ACTIVE，ARCHIVED 需显式请求；`USE_KB_SEARCH`。 |
| `POST /api/v1/kb/datasets` | `{name,description?,topK?,scoreThreshold?}` | 201 + `DatasetView` | 新建数据集；`MANAGE_KB`；审计 `kb.dataset.create`。 |
| `PUT /api/v1/kb/datasets/{id}` | 同上 | `DatasetView` | 更新 ACTIVE 数据集；`MANAGE_KB`；审计 `kb.dataset.update`。 |
| `DELETE /api/v1/kb/datasets/{id}` | — | 204 | 归档数据集（默认数据集拒绝）；`MANAGE_KB`；审计 `kb.dataset.delete`。 |
| `GET /api/v1/kb/documents/{id}/chunks` | — | `ChunkView[]` | 文档切片（不含向量）；`USE_KB_SEARCH`。 |
| `GET /api/v1/kb/documents` | `?current=1&size=20&datasetId=` | `{records:[{id,datasetId,title,sourceType,sourceRef,chunkCount,createdBy,createdAt,updatedAt}],total,...}` | 租户文档列表，可按数据集过滤；`USE_KB_SEARCH`。 |
| `POST /api/v1/kb/documents` | `{title,sourceType,sourceRef,content,datasetId?}` | 201 + 文档行 | `datasetId` 省略时落入该租户的默认数据集（不存在则惰性创建，固定 id `00000000-0000-0000-0000-000000000001`）；`sourceType` 为 `SOP`/`MANUAL`/`TICKET`；正文按 Markdown 标题/段落切成 ≤600 字切片（超长段落在句界内再切分），每片写入 256 维向量。向量默认由 `OpenAiCompatibleKbEmbedder` 调 OpenAI 兼容 `/embeddings` 生成（租户变量 `AI_EMBEDDING_MODEL`，默认 `text-embedding-3-small`，`dimensions=256`；复用 `AI_BASE_URL` 与封存的 `AI_API_KEY`，baseUrl 必须是非空绝对 URI）。`KbHashingEmbedder` 只保留给离线单测与基准。审计 `kb.document.create`，只记标题/类型/数据集/切片数，不记正文。 |
| `DELETE /api/v1/kb/documents/{id}` | — | 204 | 删除文档及其切片；审计 `kb.document.delete`。 |
| `POST /api/v1/kb/search` | `{query,mode,topK,datasetId?}` | `{mode,tookMillis,hitCount,hits:[{rank,documentId,datasetId,title,sourceType,heading,content,score,ordinal}]}` | `mode` 为 `VECTOR`/`FULLTEXT`/`HYBRID`；`topK` 1–50；`datasetId` 限定单个数据集（须存在且 ACTIVE）。PG 用 pgvector HNSW 余弦 + `to_tsvector`/`ts_rank_cd`；MySQL/SQLite 在适配器内做余弦/词法排序。HYBRID 取两路候选后 `0.65*向量 + 0.35*归一化词法` 重排。每次检索审计 `kb.query`（mode/hitCount/millis，detail 另记 `source=bench|chat|tool` 与命中数据集数）。 |
| 存储 | — | — | `kb_document` + `kb_chunk`；PG `embedding vector(256)` + HNSW + GIN 全文索引，MySQL/SQLite `embedding` 存 JSON 数组。三方言列名一致，`SchemaParityTest` 兜底。 |
| 基准 | — | — | `KbEmbeddingBenchmarkTest`（2026-12-13 本机、JDK 25、topK=10、热态中位数）：`rankTopK` 1k 切片 0.14 ms / 10k 切片 1.31 ms（旧的全排序路径为 0.28 ms / 2.49 ms，约 2 倍；结果逐位一致）；测的是进程内线性扫描，不是托管 embedding 的网络延迟；PG HNSW 路径由真引擎套件测量，见 `docs/KB-BENCHMARK.md`。 |

### 常驻服务
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/services` | `{agentId, name, runMode, mainClass?, jvmArgs?, args?, command?, scriptId?, workingDirectory, environment?, restartPolicy?, autoStart?, logMaxBytes?, logKeepFiles?, probeKind?, probePort?, probePath?, probeIntervalSeconds?, probeFailureThreshold?}` | 201 + `ServiceView` | `runMode` 为 `JAR`/`FILE`/`SCRIPT`：JAR 需 `mainClass`，FILE 需 `command`，SCRIPT 需 `scriptId` 与已渲染正文 `command`。`environment` 明文只在这里出现，落库前加信封，读面只回 `hasEnvironment`。`restartPolicy` 省略为 `ON_FAILURE`，`autoStart` 默认关，日志配额省略 10 MiB × 5。探针 `probeKind` 省略为 `NONE`（TCP/HTTP 需 `probePort`，HTTP 还需以 `/` 开头的 `probePath`），间隔省略 30（5–300）、阈值省略 3（1–10）。**机器离线仍 201**（下次连接对账补发）；机器明确拒绝 409 `SERVICE_REJECTED`；同一 agent 重名 409 `NAME_TAKEN`。写面授到 `MANAGE_SERVICES` |
| `GET /api/v1/services` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[ServiceView], total, size, current, pages}` | 当前租户；`ServiceView` 含五列探针与 `runtime{..., health, probeError}`；`runtime` 是 agent 最近一次上报的镜像，未上报为 `null`；OBSERVER 可读（读复用 `READ_AGENTS`） |
| `GET /api/v1/services/{id}` | — | `ServiceView` | 另一个租户的 id 与不存在的 id 同形：404 `NOT_FOUND` |
| `PUT /api/v1/services/{id}` | 同 POST | 200 + `ServiceView` | `version` 每次 +1，agent 拒旧版本；服务不能换机器（400）；改名撞名 409。机器离线时行照改，连接后对账补发 |
| `DELETE /api/v1/services/{id}` | `?confirmName=<服务名>` | 204 | 名字不核对 400；定义与运行镜像一起删；机器离线时下次对账补删除通知 |
| `POST /api/v1/services/{id}/start` | — | 204 | 需要活动会话：机器不可达 503 `AGENT_UNREACHABLE`，机器拒绝 409 `SERVICE_REJECTED`。手动启动清零 agent 的崩溃窗口 |
| `POST /api/v1/services/{id}/stop` | — | 204 | 同上；agent 取消待重启、进程停掉后上报 `STOPPED` |
| `POST /api/v1/services/{id}/restart` | — | 204 | 同上；手动重启是 `FAILED` 服务的恢复入口，agent 清零窗口与退避 |

| `GET /api/v1/services/{id}/logs` | `?tail=200`（1..2000；省略即 200） | `{serviceId, text, truncated, lines}` | 读该服务最新的一段输出，跨分段从新到旧拼；`truncated=true` 表示更早的行没在这次回答里（不是"就这些"）。`tail` 越界 400。读复用 `READ_AGENTS`，OBSERVER 可读；输出本身**不进审计链** |
| `DELETE /api/v1/services/{id}/logs` | `?confirmName=<服务名>` | 204 | 清空该服务的全部分段；名字不核对 400。清空是破坏性动作，写 `service.logs.clear`（detail 只记文件数），进程在跑时先关再开日志文件继续记 |

`ServiceView = {id, agentId, name, runMode, mainClass, jvmArgs, args, command, scriptId, workingDirectory, hasEnvironment, restartPolicy, autoStart, logMaxBytes, logKeepFiles, version, createdBy, createdAtEpochMillis, updatedBy, updatedAtEpochMillis, runtime}`；`runtime = {desiredState, actualState, pid, exitCode, restartCount, lastError, reportedAtEpochMillis, definitionVersion}` 或 `null`。审计动词 `service.create/update/delete/start/stop/restart`，stdout/stderr 永不入链。

### 批量命令
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/command-batches` | `{scriptId, agentIds[1..200], timeoutMillis?, concurrency?, variables?, secretRefs?}` | 202 + `{id}` | **只脚本模板**（无 ad-hoc argv）；一个脚本扇出到 1..200 台，每台复用 `CommandRun`。**并发**：`concurrency`（1..10，默认 4）由后台受限派发器按 DB 行租约真实节流。**200 台上限与发布的 100 台不同**：命令轻、只占命令通道；发布要传产物，两者不是同一量级。先逐台授权再展开，任一目标越权整批 403、不产生半批；`timeoutMillis` 1..1800000（30 分钟）、省略 60000。`variables` 最多 32 个（占位符名、值 ≤2048，明文），`secretRefs` 最多 8 个（占位符 → 资产 id）；同名同时出现在两者 400，坏名/坏值 400。密钥明文只在逐目标展开时解开，审计只记数量 |
| `GET /api/v1/command-batches` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[BatchView], total, size, current, pages}` | 当前租户的批次历史，新到旧；授到 `DISPATCH_COMMAND` |
| `GET /api/v1/command-batches/{id}` | — | `BatchView = {id, scriptId, requestedBy, status, targetCount, concurrency, timeoutMillis, cancelRequested, createdAtEpochMillis, variableCount, secretCount, targets:[{agentId, runId?, state, error?}]}` | `status` 五态 `RUNNING/SUCCEEDED/FAILED/PARTIAL/CANCELLED`，由逐目标态推导（非 SUCCEEDED 终态均计失败）；`targets[].state` 八态 `QUEUED/RUNNING/SUCCEEDED/FAILED/ABORTED/TIMED_OUT/CANCELLED/LOST`。`concurrency` 由操作员设定（1..10），由 `CommandBatchDispatcher` 按 DB 行租约填槽。批次行随命令台账 7 天保留；run 被清后目标读 `LOST`。别的租户/不存在 404 |
| `POST /api/v1/command-batches/{id}/cancel` | — | 202 + `BatchView` | 只停**尚未派发**的目标（读 `CANCELLED`），在跑目标走现有 `command.abort`，已成功保留；不假装撤回已执行命令、不自动回滚。重复取消幂等、链上只一条 `command.batch.cancel`。授到 `DISPATCH_COMMAND` |

### 文件与传输
| 方法 路径 | 参数/请求体 | 响应 | 备注 |
|---|---|---|---|
| `POST /api/v1/agents/{agentId}/files` | multipart，part 名 `file`；query：`rootId`、`path`、`replace`、`transferId`（可选，续传用） | 200 + `{transferId, sizeBytes, sha256}` | `transferId` 想复用得先过归属与一致性校验；413 = 超宽，429/409/404 各有其位 |
| `GET /api/v1/agents/{agentId}/files/roots` | — | `[{name, path, directory, sizeBytes, modifiedAtEpochMillis}]` | agent 配置的文件根；`name`/`path` 都是 root id。读授权到 `READ_FILES` |
| `GET /api/v1/agents/{agentId}/files/browse` | query：`rootId`、`path`（可空）、`limit`（1..1000，默认 200） | 目录项数组，形状同上；被窗口截断时带响应头 `X-LightningPom-Truncated: true` | `path` 相对 root；空串为根。越界/符号链接/非目录 400；不存在 404 `NO_SUCH_FILE`；agent 不可达 503。目录没有分页，`limit` 是窗口不是页号：目录比窗口长时列表被截断，并由该响应头说明，不会假装成完整目录 |
| `PUT /api/v1/agents/{agentId}/files/text` | `{rootId, path, content}` | `{backupPath}` | 原子写文本（≤256 KiB），旧字节先备份；写 `MANAGE_FILES`，审计 `file.write`（只记路径） |
| `POST /api/v1/agents/{agentId}/files/mkdir` | `{rootId, path}` | 204 | 建一级目录；父目录必须已存在；写 `MANAGE_FILES` |
| `POST /api/v1/agents/{agentId}/files/rename` | `{rootId, path, targetPath}` | 204 | 同根移动；目标不得已存在；审计 `file.rename` |
| `POST /api/v1/agents/{agentId}/files/chmod` | `{rootId, path, mode}` | 204 | POSIX 模式（如 `600`）；审计 `file.chmod` |
| `DELETE /api/v1/agents/{agentId}/files` | query：`rootId`、`path` | 204 | 删除一个文件；目录与链接拒绝；审计 `file.delete` |
| `GET /api/v1/agents/{agentId}/files/text` | query：`rootId`、`path`、`offset`（默认 0）、`limit`（1..262144，默认 65536） | `{text, sizeBytes, truncated, binary}` | 只读文本预览；`binary=true` 时 `text=null`；`truncated=true` 表示只回了开头。读授权到 `READ_FILES` |
| `GET /api/v1/agents/{agentId}/files/content` | query：`rootId`、`path` | **字节流** + `Content-Disposition: attachment; filename="…"` | 不是 JSON；失败时回到上面那份错误契约。**台账的 `COMPLETED` 写在响应体之前**：平台收全并验过摘要就收口，随后才写体，所以接它的实例死在写体中途时客户端拿到的是 **200 与截断体**（curl 退出码 18），而台账与链都说成功——校验下载请比对 `X-File-Sha256` 与字节数，别只看状态码 |
| `GET /api/v1/agents/{agentId}/transfers` | `?current=1&size=20`（1 基；`size` 默认 20、上限 200） | `{records:[{transferId, direction, state, pathDigest, sizeBytes, bytesTransferred, sha256, openedAtEpochMillis, updatedAtEpochMillis, progressAtEpochMillis, detail}], total, size, current, pages}` | `state` 有 `IN_FLIGHT`/`COMPLETED`/`FAILED`/`CANCELLED`；路径在这份表里是**摘要**，可读路径在审计 detail 里 |
| `DELETE /api/v1/agents/{agentId}/transfers/{transferId}` | `?reason=…` | 202 + `{transferId, outcome, detail}` | 取消是"指令"，终态由驱动它的那个线程写。**驱动者已死时那一句兑不了**：push 的已交付孤儿改由心跳对账收口（动作 `file.push.reconcile`），pull 的孤儿与半路孤儿目前无人收口 |

### 审计与运维
| 方法 路径 | 参数 | 响应 | 备注 |
|---|---|---|---|
| `GET /api/v1/me/permissions` | — | `{userId,tenantId,platformAdmin,roles[{id,slug,nameKey}],actions[],menus[],buttons[],scopes{type:{kind,self,ids[]}}}` | 当前认证主体在本租户的有效权限快照；菜单/按钮只用于显隐，接口仍以 Action 为准。未登录 401；权限每请求装载，角色变更后旧会话被逐出。 |
| `GET /api/v1/me/events` | — | `{events[{seq, occurredAtEpochMillis, action, detail, actor, actorDisplayName}], eventsRead, complete}` | **只关于这个账号的那一段链**：范围是认证主体自己拼出来的两个地址，**一个动作绑一个空间、两个方向都绑**——`identity.user.create`/`identity.bootstrap` 那批把登录名记进 target 的行只按 `user/<登录名>` 匹配，其余动作只按 `user/<id>` 匹配（登录名全局唯一，两个地址都只指调用者自己；登录名规则拒绝长得像账号 id 的名字，是第二道锁，读侧的绑定是第一道），没有参数可宽，所以它**不需要 `READ_AUDIT`**、也在欠改口令的豁免名单里——解释那次拒绝的东西被那次拒绝本身挡住的那条循环由这一条拆开。响应**不回显 `target`**：每一行本来就都是读者的。`actorDisplayName` 在这个部署已认不出那个账号时是 `null`（`identity.bootstrap` 的 actor 是文本 `system`，不是 id，所以它有行没有名字）。读侧从链的**末尾**倒走、最多收 **50** 条自己的行（渲染侧那道上界搬进了读侧，**自己事件这条 50 只在读侧存在一处**，列表因此回多少渲多少）；`eventsRead` 数的是这趟看过的链上行数（不只是留下的）；`complete=false` 说这一趟在走到链头之前就停了（收满 50 条或撞 walked 上限），更旧的事没读到，不是"就这些"，`complete=true` 才是走到链头、自己的行全回来了。
| `GET /api/v1/audit` | `?afterSeq=0&limit=100`（limit 1–500） | `{entries[], intact, brokenAtSeq?, possiblyMore}` | 正向翻页：游标是 `seq`，`entries[i]` 里带哈希与 `prevHash` |
| `GET /api/v1/audit/tail` | `?beforeSeq=<MAX>&limit=100`（limit 1–500） | `{entries[], intact, brokenAtSeq?, hasOlder}` | 反向读页底；`beforeSeq` 那个默认值是 `Long.MAX_VALUE`，作为 query 参数发出去要注意精度（JS number 装不下，**要么显式给一个真实 seq，要么用字符串**） |
| `GET /api/v1/audit/trail` | `?limit=100`（limit 1–500） | `{entries[]}` | 租户跨服务审计轨迹：各服务链按发生时间合并，行内带 `service`；无全局单序，不做完整性断言（完整性由 `GET /api/v1/audit/health` 逐链核验） |
| `GET /api/v1/audit/health` | — | `{events, intact, brokenAtSeq?, complete}` | 链完整性一次读全 |
| `GET /api/v1/ops/usage` | `?days=30`（1..90） | `{current:{agents,scripts,builds,transfers,alerts}, timeline:[{day,builds,transfers,alerts}]}` | 读时聚合，按 UTC 日；不是第二份计数表。读 `READ_AGENTS` |
| `GET /api/v1/ops/summary` | `?staleMinutes=15&stalledMax=&cancelRequestedMax=` | `OpsView = {staleMinutes, members, activeOwners, cannotSignIn, owingPasswordChange, agents, revokedAgents, staleAgents, neverSeenAgents, heartbeatStaleAgents, inFlightTransfers, cancelRequestedTransfers, stalledInFlightTransfers, expiredAbortInstructions, auditGaps, complete, judged, flags[]}` | 三个"窗口"型数字：`complete=false` 说明它们是**下界**不是准确值；`judged` 说的是"有没有人问过那两条阈值"，`flags` 是判定结果文本。`expiredAbortInstructions` 数的是**本实例最近一次清理**丢掉的中止指令条数，不是全集群总数（清理搭在下一次中止请求上），负载均衡后面要逐实例读。**`auditGaps` 是本实例自启动以来丢了审计行的次数**：命令已在机器上执行、记账事务却回滚，事件与链头一起消失，`seq` 仍连续、链校验四条不变式照旧全 0，因此这个数是唯一可见的证据；逐实例读、重启清零，事件级证据是服务日志里的 `AUDIT_GAP` WARN。`staleAgents` 保持原义：所有 `lastSeenAt` 早于窗口的机器，**包含已撤销与从未心跳**；新增的 `neverSeenAgents` 只数未撤销且 `lastSeenAt == enrolledAt` 的机器，`heartbeatStaleAgents` 只数未撤销、已见过心跳且早于窗口的机器。活跃数 = `agents - revokedAgents - neverSeenAgents - heartbeatStaleAgents` |
| `GET /api/v1/ops/watch` | 同上 | `WatchView = {staleMinutes, agents, revokedAgents, staleAgents, inFlightTransfers, cancelRequestedTransfers, stalledInFlightTransfers, expiredAbortInstructions, auditGaps, complete, judged, flags[]}` | **去掉账号那四个数**（成员/可用 OWNER/不能登录/欠改口令）的机器面，本来给监控进程轮询用；界面直接用它也行，但它是**轮询面，不是推送**。判定参数同规则 |

### IP 归属地（ip-geo）

| 方法 | 路径 | 请求 | 响应 | 语义 |
|---|---|---|---|---|
| `GET` | `/api/v1/ip-geo` | — | `IpGeoStatusView = {source,fileName,rowCount,sizeBytes,revision,updatedBy,updatedAtEpochMillis,autoUpdateConfigured,autoUpdateUrl}` | 当前归属地数据集状态（平台级，仅平台管理员）。 |
| `POST` | `/api/v1/ip-geo/import` | `{fileName,content}` | `IpGeoStatusView` | 手动导入 CSV 文本（`start_ip,end_ip,country,province,city` 或 `cidr,country,province,city`，`#` 注释、可带表头）；解析失败返回 400 并指明行号；整表原子替换，旧数据保留至新数据校验通过；写 `system.ip_geo.import` 审计。 |
| `POST` | `/api/v1/ip-geo/update` | — | `IpGeoStatusView` | 从部署配置的更新地址（`lightningpom.ip-geo.auto-update.enabled` 与 `.url`）拉取并替换；未配置 400；写 `system.ip_geo.refresh` 审计。调度器默认关闭，按 `interval-minutes`（默认 1440）周期刷新。 |

归属地为读时派生：`AuditEntry.sourceIp` 由 detail 的 `source=`/`clientIp=` 解析，`ipScope` 为 `LOCAL`（回环）/`PRIVATE`（RFC1918、CGNAT、链路本地、ULA）/`PUBLIC`/`NONE`，`ipLocation` 为 `PUBLIC` 且命中数据集时的地名标签；日志列表中“本地/内网/未知”文案由前端渲染。写操作请求的审计事件由过滤器绑定的对端地址自动补 `source=<ip>`（detail 已有来源者不覆盖），因此新产生的操作日志同样带来源 IP。

---

## 三条"会旧"的读法（前端最容易踩的地方）

1. **运行中命令表是一个心跳周期内的旧闻**。派发后立刻读，很可能是空表——2026-11-07 的读数：派发后 6 秒读到空，首次上报在 9 秒后。界面要么显示 `reportedAtEpochMillis` 让操作员看见它多旧，要么自己按心跳周期轮询；响应现在自带 `observedAtEpochMillis` 与 `heartbeatIntervalMillis`：前者是服务端读的时刻，后者是这份读数最旧可能落后多少。空表仍不等于空闲，但调用方不再需要自己猜 15 秒这个数。
2. **传输与运维的窗口数字是下界**：`complete=false` 时"在跑多少条"只保证不低于它。别在界面上把它当准确值写成"当前 N 条"。
3. **角色变化与停用在下一请求就生效**：有 operator 会话注册表，安全链每个请求校验一次（`OperatorSessionFilter`），会话行不在就清安全上下文并失效会话。撤角色/移除成员结束该账号在**本租户**的会话，停用结束它在**所有租户**的会话，**下一请求 401**——不是"下次登录才生效"。口令那一侧见上面 `session/password` 与 `users/password/reset` 两行。所以界面上"权限刚被撤掉"与"我还能点"**不该**同时出现；权限与会话生命周期以当前代码和测试为准。

**状态变化没有通用推送通道**：资产终端的 WebSocket 推 PTY 字节，`POST /api/v1/ai/chat` 的 SSE 只推一次模型生成的增量片段；两者都不是平台状态变更的通知。其他状态变化仍只能靠轮询，轮询频率要和心跳周期（默认 15 秒，属性 `lightningpom.agent.heartbeat-interval-millis`）对齐——轮询周期必须与心跳周期保持一致。

---

## 前端技术栈与部署形态

- **技术栈**：React 19 + Vite 8 + TypeScript 7 + pnpm + Ant Design 6.7，要求"精美专业"：主题**亮/暗可切换 + 默认紧凑**。这条只决定前端怎么写，**不改变上面任何一条契约**。
- **形态：同源**。控制面 serve 静态资源是当前配置预设的方向（cookie 那条注释就写在那里），因此不需要 CORS，CSRF 走 `GET /api/v1/csrf` 那条既有路。未登录时页面与它的资源可取（安全链放行的是 `GET` 且不以 `/api/` 开头的路径）。
- **静态外壳与 SPA 回落**：控制面从自身 classpath 的 `static/` 提供外壳，并为客户端路由做回落；三条不许遮蔽的证据在 `next-access-gateway` 的 `SpaShellTest` 那一册里（控制器路由赢、真实资源按自己字节给、`/api/` 与机器的握手路径都不给页面）。`next-dist` 产出八个服务包（`lightningpom-access-gateway-<版本>.tar.gz`、`identity-access`、`asset-operations`、`pipeline-build`、`aigc`、`observability`、`system-config`、`audit-service`）与 `lightningpom-agent-<版本>.tar.gz`、`lightningpom-runner-<版本>.tar.gz`；**前端构建物随网关（access-gateway）那只 exec jar 走**，放进 `next-access-gateway/src/main/resources/static/` 那个槽。
- **工程位置与页面**：仓库根的 `ui/`，交付登录/改口令链路加九个页签（机器与命令、资产与终端、脚本库、构建、审计与运维、纳管与撤销、文件与传输、租户/成员/账号、我自己那一页）。登录链路是 `GET /api/v1/csrf` → `POST /api/v1/login` → `GET /api/v1/session`（欠改口令时先强制改）；机器面是名单、单机面板、运行中镜像、派发、中止、结果卡。`pnpm build` 的结果提交进 `next-access-gateway/src/main/resources/static/`，开发期用 Vite 的同源代理连后端。跑法与三处与后端主张的耦合都写在 `ui/README.md`。
- **错误分派**：界面按 `code` 选话，没有 `code` 才退回状态码；`401`、`403`、`503` 各有处理（`503` 是"那台机器没有活动会话"，与"控制面没应答"是两件事），`error` 那句话只显示不判断，请求根本没送达（浏览器连不上）也是一种独立的回答。
- **读面新鲜度**：运行中命令读面自带 `observedAtEpochMillis` 与 `heartbeatIntervalMillis`，空列表另有持久能力位 `runningCommandsAdvertised` 区分"闲着"与"从未广告过上报"；中止指令的回传通道是 `GET …/commands/{commandId}/instruction`，答 `state` 四值。

## 破坏性变更（append-only，只加不删）

`next-archtests/contract-baseline.tsv` 是七面契约清单的机器读数（路由 / 帧 / 动作 / 菜单 / 迁移 / 表 / 审计动词），摘要与它同名放 `.sha256`。`ContractBaselineInventoryTest` 每次构建重算这份清单：少了或多了都红，并提示先跑 `tools/contract-baseline.sh`，再在**本节末尾追加**一行——新摘要必须出现在本节，`docs/API.en.md` 的同名节也要同一行。本节只追加，不改写旧行：旧摘要描述的是它那一天的真实表面。

- 2026-12-07 · AI 配置去准入化（七面机器基线不变）· `sha256:3b6bc45a08ee2fccb32bb3d1cb7111a1096f512fa5cf8f93c5d58f86ac5fc9ba` · 移除部署侧两道模型准入：yml `allowed-models` 与 `allowed-base-urls` / `allowed-provider-hosts` 全部删除，`POST /ai/models`、`POST/PUT /ai/providers`、聊天与嵌入路径均不再校验名单；平台目录（`ai_provider` / `ai_model`，写入受权限与审计约束）即「哪些模型可用」的唯一事实。`lightningpom.ai` 只保留 `default-base-url` / `default-model` / `default-embedding-model` / `timeout-seconds` 四个回退默认值，baseUrl 仅校验为非空绝对 URI。
- 2026-12-07 · AI 不再注入部署默认模型（七面机器基线不变）· `sha256:3b6bc45a08ee2fccb32bb3d1cb7111a1096f512fa5cf8f93c5d58f86ac5fc9ba` · `lightningpom.ai` 只保留 `timeout-seconds`；`default-model` / `default-embedding-model` / `default-base-url` 删除，`AiProperties` 对应字段与解析中的 `DEPLOYMENT` 层一并移除——未配平台目录且未配旧 `AI_*` 变量的租户解析为 `NONE`，聊天与知识库嵌入均按未配置处理（空态引导去模型配置）。
- 2026-12-07 · AI 多厂商目录、租户凭据/偏好与多轮聊天（**路由 318 → 332、迁移 153 → 154、表 105 → 109、动作 59 → 62（57 租户 + 5 平台）、菜单新增 1 页 + 2 按钮、审计动词 185 → 195**；帧不变）· `sha256:3b6bc45a08ee2fccb32bb3d1cb7111a1096f512fa5cf8f93c5d58f86ac5fc9ba` · V154 新增 `ai_provider` / `ai_model` / `ai_provider_credential` / `ai_tenant_model`；新增平台目录 CRUD/排序、租户密钥/偏好/连接测试与模型合并视图，`GET /ai/config` 扩展来源与可用性字段，`POST /ai/chat` 接受 `messages[]`/`modelId` 并向全部内置角色开放。旧 `AI_*` 变量与部署默认仍为回退；密钥和 prompt/messages 不进入响应或审计。
- 2026-12-07 · 邀请「我的列表」（**路由 317 → 318**；迁移/表/帧/动作/菜单/审计动词不变）· `sha256:bbc88f7c166c1be7dc2c40f823b8c020a31c2c8241bebb52dac408ecca562dfd` · `GET /api/v1/cross-tenant-invites/mine` 分页列出本租户发出的邀请（类型、提供侧、状态 PENDING/REDEEMED/EXPIRED/REVOKED、次数与过期时间）；不含明文，也不回对端标识。
- 2026-12-06 · 跨租户邀请码（**路由 313 → 317、迁移 152 → 153、表 104 → 105**；帧/动作/菜单/审计动词不变）· `sha256:7afb3e45dbbddd763aa071d45c77608e5505233feb5f979c2c781a2c70c252cb` · `V153`（mysql / postgresql / sqlite）新增 `cross_tenant_invite`：邀请码明文只出现一次，行内存 SHA-256 hex。四条写路由 `/api/v1/cross-tenant-invites`（创建）、`/preview`、`/redeem`、`/{id}/revoke`，均要求 `Role.OWNER` 与 `features.crossTenant()`；核销走单条条件 UPDATE（未撤销/未过期/次数未满）原子完成并创建 grant/share，拒绝同租户自领、双边审计、按用户+租户限流；预览只回脱敏名称，不含对端租户或资源 id。
- 2026-11-19 · 基线建立 · `sha256:e7b29ecf33c7a8461d592a2f50b150ab77b1b107857b05b1a25cbf71b457f7bd` · 路由 221 / 帧 82 / 动作 47（44 租户 + 3 平台）/ 菜单 28 / 迁移 103 / 表 70 / 审计动词 131。
- 2026-11-20 · 审计修复批· **响应时间字段统一为 epoch millis** · `sha256:e7b29ecf33c7a8461d592a2f50b150ab77b1b107857b05b1a25cbf71b457f7bd`（七面机器基线不变）· 凡 ISO 字符串/Instant 的视图时间字段一律改名 `*EpochMillis` 并为毫秒数（可空者为 number|null）：identity/alert/asset/agent/command/script/service/transfer/invitation/session/backup/rollback 等域；请求体时间字段（silence 的 `silentUntilEpochMillis`、脚本乐观锁 `expectedUpdatedAtEpochMillis`、触发器 `expiresAtEpochMillis`）同步。旧 ISO 客户端不兼容。回放夹具与生成契约模块已重录。
- 2026-11-21 · 控制台对象切分· **菜单 28 → 29（9 页 + 20 按钮）、迁移 103 → 104** · `sha256:73434a1a1f9f19960a7e46ec5420c8729ccf25ce47503dd67748df55cc358768` · `V104`（sqlite + mysql）下架 `enroll`、`transfers` 两个 PAGE（纳管/撤销回到机器对象、传输账本成为机器页 tab），把 `transfers.cancel` 的父级从 `transfers` 改到 `agents`，并新增 `registries` PAGE 与 `registries.create`/`registries.delete` 两个 BUTTON（`MANAGE_DOCKER_REGISTRY`，OWNER）。`MenuCatalog` 同步；`ContractBaselineInventoryTest` 的 `menuSeeds` 改为按文档顺序解析 `INSERT`/`DELETE`，让后续迁移可以下架菜单。路由 / 帧 / 动作 / 表 / 审计动词不变。
- 2026-11-21 · 升级中心 P0/P1/P2· **路由 221 → 224、迁移 104 → 106、表 70 → 71**（菜单 30 不变）· `sha256:48df703b65e0cb72171c61aa2d83898e1d6ec092c373932990971a6c283cbd38` · 新增只读与进度读路由 `GET /api/v1/updates/check`、`GET /api/v1/updates/jobs`、`GET /api/v1/updates/jobs/{id}`（授权在应用服务：平台单要平台管理员，agent 单要 `REVOKE_AGENT` 且限本租户）；`V105`（sqlite + mysql）加 `home` PAGE，`V106`（sqlite + mysql）建 `upgrade_job`（阶段机 `PENDING/DOWNLOADING/VERIFYING/STAGED/APPLYING/SWAPPING/HEALTH_CHECK/SUCCEEDED/FAILED/ROLLED_BACK/CANCELLED`）。执行器（下载→验签→切指针→重启）尚未落地，写路由缺失。
- 2026-11-21 · 升级中心 P2 执行器落地· **路由 224 → 225**（表/迁移/菜单不变）· `sha256:9b15cefa996cb3461a26228c3083123a534b538c305c5eb63694ff26b7c8ceed` · 新增 `POST /api/v1/updates/platform/jobs`（平台管理员）：解析发布源→下载（1 GiB 上限）→sha256+Ed25519 验签→解包到 `releases/<version>/`（拒绝已存在目录与越界条目）→原子切 `current` 指针→经 `RestartHook` 重启→健康窗口内由**新进程**读 `run/upgrade-result.json` 宣告 `SUCCEEDED`，超时/失败则把指针切回旧值并重启（`ROLLED_BACK`）。部署侧需配 `lightningpom.upgrade.restart-command`，未配时 hook 返回「未真正重启」，执行器如实报 `FAILED` 而不是假装成功。
- 2026-11-21 · 升级中心 P2 agent 进度帧· **帧 82 → 83**（路由/表/迁移/菜单不变）· `sha256:451165555f10bfd7505607ce4e14d04761533b7cbebcab546d761629dbff0d83` · 新增 `AGENT_UPGRADE_PROGRESS(87)`（`AgentUpgradeProgress(upgradeId, stage, percent, detail)`）：agent 在接收、暂存、apply 三处上报百分比；控制面把帧折叠进 `upgrade_job`，**job 的 id 就是 `agent_upgrade.id`**（同一尝试，不需要新增映射列）。REPORT 仍是台账记录的阶段判定，此帧只是中间的进度。
- 2026-11-22 · 升级真重启闭环（路由/帧/动作/表/迁移/菜单全不变）· 补齐 `lightningpom.upgrade` 部署配置（install-root / restart-command / restart-timeout-seconds / backup-command / backup-timeout-seconds / require-backup / health-window-seconds，均有环境变量覆盖）。`RestartHook` 默认实现改为 `CommandRestartHook`：显式命令优先，缺省回落到交付包 `bin/restart.sh`（Windows `bin/restart.cmd`），两者皆无才返回 false、执行器如实回滚（不假装成功）。Windows WinSW 外层改由 `bin/run-current.cmd` 启动时读文本 `current` 指针定位 release jar，消除「文本指针 vs junction」冲突；agent/runner 仍用 junction。契约面无变化，仅部署接线与门禁/文档收口。

- 2026-11-22 · 命令拒绝审计与可选黑名单（路由/帧/动作/表不变；**迁移 106 → 107**）· `sha256:65dd1a7ae52f578c9dd86845f1bc1992b3d6479e230a8f467ecd2da4c46d05f8` · 新增审计动词 `command.rejected`（`V107`，sqlite + mysql）：部署侧可配 `lightningpom.command.guard-enabled`/`denied-argv` 的显式拒绝策略命中结构化 argv 时，命令在派发到机器前被拒，事件记 argv 与命中规则。该策略是纵深防御而非安全边界（可被 shell 重建绕过），默认关闭；真正边界仍是 RBAC 与资产/机器行授权。终端 `terminal.open` 审计补记握手采集的 `clientIp`/`userAgent`。审计动词 131 → 132。
- 2026-11-22 · Token 触发器 + min-interval 削峰（**路由 225 → 229、迁移 107 → 108、表 71 → 72**；动作/帧/菜单/动词不变）· `sha256:151cca13d92f2a99195702e168bbc9556b75382e3cc782ae8310d59c25c02d53` · 新增 `build_trigger`（`V108`，双方言）：Bearer token（`bt_` 前缀、行存 SHA-256 + 8 字符前缀、明文只回一次）触发一个构建配置。四条路由：创建/列表/撤销（会话 + `MANAGE_BUILDS` + 配置行范围）+ 公开门 `POST /api/v1/build-triggers/run`（无会话无 CSRF，token 不指定 runner/分支）。每次调用重读创建者当前权限；`min_interval_seconds` 由单条条件 UPDATE 扣减，是削峰第一层。复用 `build.run` 审计（actor `build-trigger:<id>`），不新增动词。
- 2026-11-23 · 升级中心收口（**路由 229 → 228、迁移 108 → 109、表 72 → 71、审计动词 132 → 131**；帧/动作/菜单不变）· `sha256:3dd843ba54a6b24a1aaa3343be1143cf9bd74613d4f994141b959a01a0cbb906` · agent 升级并入「检查更新」一招：包/版本/签名取发布通道最新 agent release，`POST /api/v1/agents/{agentId}/upgrade/precheck` 请求体删除（不再手填版本），新增只读 `GET /api/v1/agents/{agentId}/upgrade/target`（权限同 `REVOKE_AGENT`）给面板显示「当前 → 目标」；同时废弃平台遗留手填预检 `POST /api/v1/system/upgrades/precheck` 与其历史 `GET /api/v1/system/upgrades`，`V109`（双方言）删 `system_upgrade_check` 表与 `system.upgrade.precheck` 动词。
- 2026-11-24 · 身份认证与个人账号加固（**迁移 109 → 110、表 71 → 72**；路由/帧/动作/菜单/动词不变）· `sha256:91788f6e8b337bff48c62a64c467f13c152f9695a4d600da2523ce565ce50f2d` · `V110`（双方言）新增 `login_throttle_state`，支撑按 key 原子准入与预留退款；MFA 登记/确认/消费/关闭绑定同一密文 revision，全部验证码入口共享限流；租户列表增加 `status`，OIDC/切换/邀请只进入 ACTIVE 租户，SUSPENDED 当前租户保留最小恢复路由；UI 登录与 MFA 重提保留 tenant；Agent 私钥改为 0600 临时文件原子落盘并 fail-closed。
- 2026-11-24 · 登录页租户选择（**路由 228 → 229**；迁移/帧/动作/菜单/表/动词不变）· `sha256:ecec995a6b6c1b7b3d67681d79bae77d4b3f36b1f5c1f293c808b9409ac2154e` · 新增公开只读 `GET /api/v1/login/tenants`，只返回 `lightningpom.login.tenants` 配置中的 ACTIVE 租户 id 与显示名，不暴露成员关系；登录页由自由文本改为配置项与最近使用租户组成的只选下拉框，保留 `STANDALONE` 默认项。
- 2026-11-24 · 租户、组织与权限加固（**迁移 110 → 113、表 72 → 73**；路由/帧/动作/菜单/动词不变）· `sha256:49e43f50b20f191edd4e103e28c32c4d60d8a1f2dd02892afdf4aa3ccf150d72` · `V111` 清理孤儿动态授权并回填租户 RBAC 锁，`V112` 增加平台管理员全局 guard，`V113` 落实租户显示名唯一约束；角色授予统一防提权，legacy/动态权限与账号停用共享不变量，成员读写执行 row scope，租户停用关闭终端，角色编辑器保留存量 action。
- 2026-11-25 · Agent 纳管与会话加固（**迁移 113 → 116、表 73 → 74**；路由/帧/动作/菜单/审计动词不变）· `sha256:6e03ac50fa2742fedc1865439dd04c5e6f6b0c6e761b9aca93ff5d5f580e7eef` · `V114` 将 agent 名称/公钥唯一性改为仅活跃行，`V115` 增加 revocation epoch 与跨实例会话路由，`V116` 增加加密任务队列表 `agent_session_task`。公钥注册入口统一要求规范 Ed25519 SPKI；cluster 撤销通过同事务 outbox 关闭 pending/active 连接。V114 需要停旧节点的维护窗口，不能与旧二进制混跑。
- 2026-11-25 · 一期流水线与可靠取消（**路由 229 → 246、帧 82 → 84、动作 47 → 50、菜单 30 → 40、迁移 116 → 120、表 74 → 81、审计动词 131 → 138**）· `sha256:ebbb05b8be51b169d317a75c3d21d621476325bc94511e8403dd221ecca72c0a` · 新增定义/运行/阶段/日志/产物/取消/重跑路由，`STAGE_EXIT_ACK(88)` 与 `StageExitResult`，三个 pipeline 权限点、页面与九个按钮，`V117` 取消确认列、`V118` 菜单、`V119` 核心表、`V120` 日志块。取消只有干净 ACK 才落 `CANCELLED`，否则 `ABNORMAL`；NOTIFY delivery 与 stage 结果分离；真实 MySQL 覆盖行锁、活跃槽位、fencing 与恢复 ACK。
- 2026-11-26 · 双向重连对账（**帧 84 → 86**；路由/动作/菜单/迁移/表/审计动词不变）· `sha256:740866d0a3fb35bf6095d868f87a7024a3268c6a10cc74c9cdae2b873c3ad9df` · 新增 `STAGE_ACTIVITY(89)` 与 `STAGE_ACTIVITY_ACK(90)`：runner 在握手后与每次心跳上报自己仍在执行的 stage（空列表同样上报，`idle=true` 即确认）；控制面对已终态 run 仍被上报的 stage 补发带 token 的停止帧，迟到的 `STAGE_EXIT_ACK` 只写 `cancel_ack_*` 与审计、不改 run 终态。`PATCH /api/v1/pipelines/{id}` 缺 `enabled` 由静默停用改为 400 `INVALID_REQUEST`。
- 2026-11-26 · 心跳失联审计（**审计动词 138 → 139**；路由/帧/动作/菜单/迁移/表不变）· `sha256:dc6080fe6de76194a465fc6e5fe9a9ee2f8f431f89fa7680512e1a92fab0dac6` · 新增 `pipeline.agent.unreported`：控制面记录每个已认证 agent 的最近 `STAGE_ACTIVITY`，连续两个心跳周期未上报时审计一次，恢复上报后重新计时；stage 视图同时返回 `cancelAckAtEpochMillis`，区分未确认与确认失败时间。
- 2026-11-26 · 运营收口修复（**迁移 120 → 121、表 81 → 82**；路由/帧/动作/菜单/审计动词不变）· `sha256:ab7e47b3b3d6da956861be120483e46f7de6c99c7c16732b17351b874a9a6d58` · `V121`（双方言）新增 `build_release_rollback_target`，把回滚请求选择的目标持久化，driver 不再扩大为整批回滚；升级拒绝已安装版本时保留原目录，发布后续拉取失败保留已交付计数，备份命令改为有界并发排空并真正执行超时；常驻服务 runbook 同步探针越阈值后的重启策略。
- 2026-11-26 · 流水线运营加固（**迁移 121 → 122**；路由/帧/动作/菜单/表/审计动词不变）· `sha256:5d78e561e17368ec4bf48a193134ccc4b3f105ee925dc90fa2c7a626ef43d6fa` · `V122`（双方言）为 NOTIFY delivery 增加提交边界 `send_started_at_epoch_millis`，并通过删除触发器在保留复合租户外键的同时等价清理阶段定义历史引用；取消响应时间统一为 `cancelRequestedAtEpochMillis`，日志 exact-limit 页正确返回 `done`，超限写入可见截断标记，产物索引同步阶段计数，runner 缺失/撤销统一返回 410 `ARTIFACT_EXPIRED`；触发与复制接口拒绝缺失或非 `MANUAL` 输入。
- 2026-11-26 · 流水线二期（**路由 246 → 262、帧 86 → 87、动作 50 → 51、菜单 40 → 41、迁移 122 → 127、表 82 → 87、审计动词 139 → 148**）· `sha256:71dbc9754fa01af875a7b083f7bb09c801a3e754019bb0d5cc8998255ff51606` · 新增 cron/webhook 触发器、审批、受限并行、SCRIPT fan-out 与 `COMMAND_OUTPUT(91)`、RELEASE v2 多上游批次、租户内模板库；`V123`–`V127` 为双方言迁移，webhook 密钥只返回一次并按 AES-GCM 信封保存。
- 2026-11-27 · 三期 3A.1 领域与契约（**路由 262 → 264、迁移 127 → 128、审计动词 148 → 150**；帧/动作/菜单/表不变）· `sha256:0e25d0043057de5e6bff9f2fa8e724d9cd8b7c44acbba0c0c3a222af45a912b9` · 新增定义 v2、图与表达式编译校验、JDBC 持久化、模板/复制、`validate` 与 `upgrade-format`；`V128` 双方言回填 v1 默认值。三期开关默认关闭，3A.1 不启动 v2 run；`ANY/QUORUM` 与 `PIPELINE` kind 分别留到 3C/V130。
- 2026-11-27 · 三期 3A.2 执行器（**路由 264 → 270、迁移 128 → 129、审计动词 150 → 152**；帧/动作/菜单/表不变）· `sha256:9d41e3b7d1aebd84d8d16b057371643ad639ff804c4a09c1e8290e7c38f2c536` · 新增 V129 run/stage 队列与 attempt 模型、ALL DAG 执行、条件/失败策略、持久重试/超时、finalizer、PIPELINE 审批、取消/恢复、运行图、暂停/恢复/整 run 重试及审批 id 路由；`CANCELLING/PENDING` 与 attempt 过滤进入契约。单阶段人工重试、BRANCH quorum、ANY/QUORUM 仍留后续批次。
- 2026-11-28 · 三期 3B.1 组合（**路由 270 → 274、迁移 129 → 131、表 87 → 98、审计动词 152 → 154**；帧/动作/菜单不变）· `sha256:8625393fee5307ab5580611fb749330b4d184e992c739aeb2c32b51ede868861` · 新增 SYNC/ASYNC 子流水线、父子/root lineage、显式参数/输出/产物映射、取消级联、不可变 revision/restore、24 小时 simulate 与 `DRY_RUN`；V130 同时提供 ASYNC 事件 CAS 与后续组合表，V131 保存 revision 和模拟结果。同租户链、跨租户授权、矩阵/循环与分支 quorum 仍留后续批次。
- 2026-11-28 · 三期 3B.2 同租户链（**路由 274 → 279、动作 51 → 52、迁移 131 → 132、审计动词 154 → 160**；帧/菜单/表不变）· `sha256:06672aa093c11e7c3700e8c4142d04cee35776d5f58579f8ee09b0d248236433` · 新增链 CRUD 与链事件读取、`MANAGE_PIPELINE_CHAINS`、终态事务 outbox、幂等派发、SKIP/QUEUE、TTL/深度/lineage/环与队列上限、审计和 `pipeline_chain_event_total`；审计动词为 `pipeline.chain.create/update/delete/dispatch/skip/fail`。V132 为链软删除与查询索引。跨租户 grant、模板共享、统一队列与 3E 配额不在本批。
- 2026-11-28 · 三期 3C 高级编排（**路由 279 → 280、迁移 132 → 133、表 98 → 99、审计动词 160 → 161**；帧/动作/菜单不变）· `sha256:4cfafd753905fa37aedde4aedf01a367f2b39cd7dc18f5d4f38a877fca596da2` · 新增 ANY/QUORUM 阈值与短路取消、矩阵/动态扇出、FOR_EACH/WHILE、父子实例聚合与输出汇总、BRANCH quorum 逐人投票/CAS、V133 人工阶段/实例重试幂等请求与 `pipeline.run.retry.stage`；运行详情支持实例折叠、审批票数和阶段重试。旧 attempt、日志与产物不覆盖，v1 路径不变。
- 2026-11-28 · 三期 3D 工作台契约（**路由 280 → 282、迁移 133 → 134、审计动词 161 → 163**；帧/动作/菜单/表不变）· `sha256:315ac17141a55066df5be07ab14e08bcf5f1f5f52d5807ce1b596bcf43e28613` · 新增 JSON/YAML 导入导出、`graphEditorEnabled` 能力字段与扩展运行图 DTO（实例、attempt、耗时、条件/join、队列、子 run、阻塞原因）；V134 补齐 `pipeline.import/export` 审计动词。导入默认禁用且限制 4 MiB，导出不含 secret 明文。
- 2026-11-29 · 三期 3E.1 跨租户授权（**路由 282 → 286、动作 52 → 53、迁移 134 → 135、审计动词 163 → 166**；帧/菜单/表不变）· `sha256:4fe8150d8f7b7d6ddccc71dc774474647ce12c9ff76dc26a3a0cb4af527c018b` · 新增 `GET/POST /api/v1/pipeline-grants`、`POST /api/v1/pipeline-grants/{grantId}/approve|revoke` 与 `MANAGE_PIPELINE_GRANTS`（仅 OWNER）；grant 双边镜像（同 grantId、INBOUND/OUTBOUND）、批准生成对端镜像、撤销双边停触发；跨租户链必须引用 OUTBOUND 镜像且双边 approved/enabled/未过期，派发前双边重校验，`SKIPPED/GRANT_REQUIRED|GRANT_EXPIRED`，错误码 `PIPELINE_GRANT_INVALID`(422)/`PIPELINE_GRANT_REQUIRED`(403)/`PIPELINE_GRANT_EXPIRED`(403)；V135 种入 `pipeline.grant.create/approve/revoke`；双方租户各写审计。scope 固定 6 枚举，无写权限。
- 2026-11-29 · 三期 3E.2 跨租户模板共享（**路由 286 → 290、动作 53 → 54、迁移 135 → 136、审计动词 166 → 169**；帧/菜单/表不变）· `sha256:a3f4d88a72031e154b499b2a00367a83a2f04f60947f0f71002faa93d87dc7aa` · 新增 `POST /api/v1/pipeline-templates/{id}/shares`、`GET /api/v1/pipeline-template-shares`、`POST /api/v1/pipeline-template-shares/{shareId}/approve|revoke` 与 `MANAGE_PIPELINE_TEMPLATES`（OWNER/OPERATOR）；共享行存于所有者租户、接收方按 grantee 列批准，任一方撤销立即阻止未来实例化；可移植视图只输出占位符（`{{resource:stage.field}}` / `{{secret:stage.name}}`），不含所有者租户 id、真实资源 id、secret 引用或运行历史；实例化必须覆盖全部占位符且绑定当前租户的 BUILD_CONFIG/SCRIPT/AGENT/CHANNEL/SECRET，否则 `PIPELINE_TEMPLATE_BINDING_INVALID`(422)；单模板最多 50 租户；V136 种入 `pipeline.template.share/approve/revoke`；APPROVAL/PIPELINE 阶段因引用租户内人员/定义而不可跨租户共享。
- 2026-11-29 · 流水线审计词表对齐（**迁移 138 → 139、审计动词 175 → 178**；动作/路由/帧/菜单/表不变）· `sha256:bee67bbdad6b254cb84c570f543934b28fae50a99019c72ef4b1fd5fa021e7d3` · V139 种入 `pipeline.chain.fire` / `pipeline.run.pause` / `pipeline.run.resume`；`PipelineChainReconciler` 与 `RunPipelineUseCase` 改用规格词名，旧动词保留在 `audit_action` 中用于描述历史行。
- 2026-11-29 · 流水线并发槽位与跨租户 CALL（**迁移 139 → 140**；动作/路由/帧/菜单/表/审计动词不变）· `sha256:0561e8f407f580a78b4e50cdd310221693c505c24884647dda16ce5b68976adf` · V140 把 `active_slot` 从生成列改为真实槽位号并恢复 `uq_pipeline_run_key_active`：QUEUED 不占槽，claim 时分配该并发键的最小空闲槽，终态与重开释放；子流水线幂等键改为 `sub:<parentRunId>:<stageRunId>:<instanceKey>`；跨租户子流水线保存时校验双边 `CALL` grant 并在两侧已授权定义集上检测环。
- 2026-11-30 · P2 流水线能力补齐（**路由 299 → 300、菜单 41 → 45、迁移 140 → 141**；动作/帧/表/审计动词不变）· `sha256:8ddb86db2c0c6a1d739ca49c1180cf7a83eadb203e9348ac67b71dc6c19ebfc6` · V141（双方言）新增 `pipelines.chains/grants/templates/quota` 四个按钮，并把前三项授予 OWNER；新增只读 `GET /api/v1/pipeline-chains/{chainId}/events`；前端补跨租户授权页、运行图 lineage 与大图窗口化、链表单 grant/对端租户/最近事件；表达式新增 SECRET `isAvailable/isSet`，stage configVersion 增加显式 v1→v2 纯转换器，MySQL 链事件 claim 改用 `FOR UPDATE SKIP LOCKED`。
- 2026-11-30 · 跨租户子流水线执行（**迁移 141 → 142、表 99 → 101**；路由/帧/动作/菜单/审计动词不变）· `sha256:4d28a033f7b7aa5db5c81204b7e2cbb7216212b068302557a1c40aa2cf2f2d21` · V142（双方言）新增 `pipeline_cross_tenant_run_link` 与 `pipeline_cross_tenant_artifact_link`：父租户通过双边 `CALL` grant 在子租户原子创建 run/queue/audit/link，子 run 的脚本、agent、secret、队列、配额与审计按子租户解析；SYNC 内联回传，ASYNC 使用 link lease/CAS outbox，取消与祖先回溯统一按 link 路由。grant 撤销/过期只阻止新提交，不中断已创建子 run。运行图节点新增 `subRunTenantId/subRunDefinitionId`，跨租户摘要新增 `outputsAllowed`；用户读取仍需双边 `READ_STATUS/READ_OUTPUT`。stage 错误码补充 `SUBPIPELINE_GRANT_REQUIRED/EXPIRED` 与 `SUBPIPELINE_CALLBACK_FAILED`。
- 2026-12-01 · 首页任务优先与聚合读取（**路由 300 → 301**；帧/动作/菜单/迁移/表/审计动词不变）· `sha256:7feb85f178a73c5b786f13d76266be39809f40912940d4a04dbd9e76f6300813` · 新增只读 `GET /api/v1/alerts/summary`：一次返回规则总数/启用数/严重度分桶与投递总数/状态分桶，固定零值，两条聚合 SQL 都在租户过滤内计数，授到 `READ_ALERTS`，租户取当前会话。`OpsView` 增加 `neverSeenAgents` 与 `heartbeatStaleAgents`（均排除已撤销；前者是 `lastSeenAt == enrolledAt`，后者是已心跳但超过 `staleMinutes`），`staleAgents` 语义不变。首页首屏从 8 个读取降为 6 个并移除 200 条列表读取，新增“当前需要关注”、概览/图表页签与原生链接 KPI；轮询只在有在途传输或待处理投递时读两个汇总。
- 2026-12-03 · 缺陷收敛批次（**动作 58 → 59、帧 87 → 88、迁移 142 → 143**；路由/菜单/表/审计动词不变）· `sha256:f4c0d8099f0497d89a7d91d929ccab86a89a760ac45005b1289d07c8346e527e` · 新增租户动作 `COMMAND_ENVIRONMENT`（OWNER+OPERATOR），把“能否指定子进程环境”与“能否派发命令”拆开：无此动作的调用方仍能跑命令，环境叠加层被丢弃而非整个请求被拒；V143（双方言）只加行不删行，把该动作授予既有租户角色与平台模板。新增帧 `COMMAND_REFUSED(92)`：agent 的执行策略拒绝命令时回自己的拒绝帧（带 `EXEC_*` 原因码），控制面把它映射为 `FAILED` + `failureReason=POLICY_REFUSED:<code>`——拒绝是终态，不再表现为超时。`GET /api/v1/audit/health` 增加审计锚点判定与其新鲜度（必填字段）：`anchorVerdict`（`INTACT/CONTRADICTED/UNANCHORED/DISABLED/UNCOMPARED` 五种互不相同的结论）、`anchorAgeMillis`、`anchorStale`；锚点默认仍关闭，但 cluster 部署必须显式决定（配置目录或显式放弃），否则启动即失败。SMTP 告警通道接入出站策略（此前只有 webhook 受保护），出站 HTTP 增加有界重试与超时，S3 对象存储补齐 connect/request 超时与响应体上限。
- 2026-12-03 · 命令通道协议 2.0：删掉绝对路径帧（**帧 89 → 88**；路由/动作/菜单/迁移/表/审计动词不变）· `sha256:19d9eb3bcc1c33664e018d20d77251893f20c45e9244d6a9fe24800db8852802` · `COMMAND_DISPATCH_V2(93)` 成为唯一命令帧，载荷 `CommandExecutionSpec` 用 `rootId` + `relativePath` 取代对端指定的绝对路径，附 `pathPrepend`（逐条校验绝对路径且非 world-writable）与 `policyId`。协议主版本升到 2.0，旧 `COMMAND_DISPATCH(6)` 与 `CommandDispatch` 一并删除，不再保留第二条指定目录的路径；包清单 `COMPATIBILITY` 的协议区间随之改为 2.0–2.99。控制面只在对方于 HELLO 宣告 `exec.policy`（本机存在执行根且处于 enforce 模式）时才发 V2，否则以 `AgentPolicyUnsupportedException` 明确拒绝，不做静默降级；`--execRoots/--execPolicy/--execPolicyShadowUntil` 已贯通到 agent 的命令与服务执行器：enforce 无执行根、shadow 有执行根但无日落日期、或 shadow 已过期，均在启动时拒绝。

---
- 2026-12-03 · 命令通道 V2 接线与证明（**迁移 143 → 144**；动作/帧/路由/菜单/表/审计动词不变）· `sha256:9941d6960bb9f68f0ed9965c822ed402f94a625b0b78f8401f1ced0ffc2eedf4` · 新增 `command_run.environment_dropped` 列与运行视图字段；命令请求支持 `rootId`/`relativePath` 走 V2 帧；`CommandResult` 增加 policy/cwd/env 摘要证明字段；SMTP `security=NONE` 创建即 400 拒绝
- 2026-12-03 · 运行行补执行证明（**迁移 144 → 145**；路由/帧/动作/菜单/表/审计动词不变）· `sha256:75a47e7ad156ebaea808ee9f8b5604ed0f73bf3c96938187a3086f64cb138012` · `command_run` 新增 `policy_id` / `cwd_root_id` / `cwd_relative` / `env_names` / `env_sha256` / `refusal_code` / `refusal_field` 七列（全部可空，旧行与未报告时读作 null，含义是"没有证明"而不是"干净的一跑"）；运行视图与回放形状同步带上这七个字段。读一行运行记录即可看到由哪本规则决定、在哪个根与相对目录下、带着哪些环境变量名与摘要；被拒的命令额外带原因码与字段名
- 2026-12-03 · 机器拒绝成为独立的失败原因（**迁移 145 → 146**；路由/帧/动作/菜单/表/审计动词不变）· `sha256:8d3cb24ddaf339bdf9af842372d4dcab94ba0da45cb56cdd627db5dace9fd78a` · `ck_command_run_failure` 此前只允许四个传输类原因，导致真实拒绝写库时被 CHECK 挡下、运行行永远停在 RUNNING；现在允许 `POLICY_REFUSED:<code>` 前缀与 `AGENT_POLICY_UNSUPPORTED`，并把 `failure_reason` 放宽到 64 字符。SQLite 侧按 V28 的写法重建表并复原两个索引
- 2026-12-05 · 最小 AI 闭环（**路由 +2、迁移 146 → 147、审计动词 178 → 179**；帧/动作/菜单/表不变）· `sha256:827165608e5ad0b98b5f84dc3335b9a8041892e24ce40982ae973ed48556979f` · 新增 `GET /api/v1/ai/config`（掩码配置读）与 `POST /api/v1/ai/chat`（SSE，delta/done/error 三类事件）。模型 baseUrl 只允许来自部署白名单与租户封存变量，请求体不能指定；JDK HttpClient + Jackson 直连 OpenAI 兼容协议，`structured=true` 发送严格 JSON Schema。每次调用追加 `ai.invoke` 审计，detail 只记模型、主机、状态、字符数与耗时。
- 2026-12-05 · MCP 只读骨架（**路由 +1、迁移 147 → 148、审计动词 179 → 180**；帧/动作/菜单/表不变）· `sha256:074593d9cacff3b0d4f6102eadabcb44374d2c5b851f9ef6eb8981947ae34c82` · 新增 `POST /api/v1/mcp`（JSON-RPC 2.0：initialize / ping / tools/list / tools/call）与 12 个严格 schema 的只读工具。令牌自证租户/客户端/过期时间，HMAC 用 `CredentialKeyring` 活动密钥签名；独立过滤器注入 OBSERVER Principal，CSRF 豁免；每次工具调用委托既有 use case 并追加 `mcp.call`。最小实现不含客户端注册表与即时撤销，过期或轮换密钥即撤销。
- 2026-12-05 · MCP 客户端注册表与管理面（**路由 +4、迁移 148 → 149、表 101 → 102、审计动词 180 → 182**；帧/动作/菜单不变）· `sha256:d9485e56ad7291ca6fb588969b9ef96fad8297be18f3768aabc9869e57101a92` · 新增 `mcp_client` 表与 `GET/POST /api/v1/mcp-clients`、`DELETE /api/v1/mcp-clients/{id}`、`POST /api/v1/mcp-clients/{id}/test`：注册时明文 token 只回一次，库存 SHA-256 与 AES-GCM 密文；过滤器按行校验，撤销下一请求即 401，连通测试只在服务端解封验签。审计 `mcp.client.create` / `mcp.client.revoke`；管理面在系统页“MCP 客户端”页签。

**STDIO 桥**：`com.lightningpom.controlplane.mcp.McpStdioBridge` 逐行读 stdin 的 JSON-RPC，带 `Authorization: Bearer <token>` POST 到 `LIGHTNINGPOM_MCP_URL`（默认 `http://127.0.0.1:8080/api/v1/mcp`），把响应逐行写 stdout。它不自带工具、不落盘、不打印 token；token 从 `LIGHTNINGPOM_MCP_TOKEN` 环境变量读。
- 2026-12-05 · RAG 知识库（C2；**路由 +4、迁移 149 → 150、表 102 → 104、审计动词 182 → 185**；帧/动作/菜单不变）· `sha256:2b0e90259890682c9e094f555e63641277098354f4ae3293f879be2e208d52ed` · 新增 `kb_document` / `kb_chunk` 三方言表（PG `vector(256)` + HNSW + GIN，MySQL/SQLite JSON 向量），`GET/POST /api/v1/kb/documents`、`DELETE /api/v1/kb/documents/{id}`、`POST /api/v1/kb/search`；检索测试台并排比较 VECTOR/FULLTEXT/HYBRID 的 topK、命中与延迟。
- 2026-12-06 · 租户目录与权限缓存批次（**路由 312 → 313、迁移 151/152（PG 为 V3/V4）、表不变、动作/菜单不变**）· `sha256:37d6861e26127f4ca5b4b94e093ec59c0cb55c1eea28bc99766332272967cfa8` · 新增 `GET /api/v1/tenants/self-serve`（自助建租户的门面状态：开关+上限+blocked）；迁移给 `tenant.visibility`（PUBLIC/HIDDEN，存量默认 PUBLIC）与 `tenant_member_rbac.version`（权限快照版本）；登录目录固定首条为本部署保留租户（`standalone:true`，`displayName` 为空由客户端本地化），其余为配置目录 ACTIVE 且非 HIDDEN；`GET /api/v1/tenants` 支持 `q` 名称过滤与超过一页的服务端检索；`OperatorView` 增加 `displayName`。
- 2026-12-09 · 凭据轮换守卫与 MCP 一次性确认（**迁移 154 → 156、表 109 → 111**；路由/帧/动作/菜单/审计动词不变）· `sha256:6edbbc119dbc648f4f61484e74969bece68222529032f2ea23e5febda2b734cb` · `V155` 新增 `credential_rotation_guard`（单行守卫，让并发轮换在版本检查上串行，消除 TOCTOU）；`V156` 新增 `mcp_confirmation`（按 token 自带随机 jti 作主键，条件 DELETE 使确认 token 只能用一次，过期行在每次 remember 时清扫）。PG 侧 baseline 不可改，两表由 `V7` 增量承载。两表均为平台级/无租户列，属已登记的设计取舍。
- 2026-12-09 · Build Hook 投递台账（**迁移 156 → 157、表 111 → 112**；路由/帧/动作/菜单/审计动词不变）· `sha256:9b066c0927d40aa3b98c5fe4c9dd34849c722792b78b1b1e831eeae88380a61e` · `V157` 新增 `build_hook_request`：签名只证明投递来自持有密钥的人，不证明只投递过一次；五分钟窗口内同一签名对可重放，每次都会再起一次构建。台账以 (租户, 配置, 幂等键) 为主键，幂等键由投递自身派生（发送方给了 `X-LightningPom-Event-Id` 就用它，否则用签名覆盖的时间戳+正文摘要），重复投递在主键上失败并回 409 `BUILD_HOOK_REPLAYED`。构建未能启动时释放占位，让发送方重试被当作首次而非重放。行在窗口关闭后由构建 cron 清扫（10 分钟）。PG 侧因 baseline 不可改，改由 V5/V6/V7 增量承载 `build_hook_request`、`agent_metric_cleanup` 种子与 `credential_rotation_guard`/`mcp_confirmation`。
- 2026-12-09 · KB/MCP 独立写动作与集群拒绝语义（**迁移 157 → 159、动作 57 → 59（仅租户侧）**；路由/帧/菜单/表/审计动词不变）· `sha256:891a44995d2126a37a8eeb051ff8e363fa324c97021643ae15ebfa74d412d5cc` · 新增租户动作 `MANAGE_KB` 与 `MANAGE_MCP_CLIENTS`（OWNER；知识库与 MCP 客户端管理不再复用 `MANAGE_TENANT_VARIABLES`）；`V158` 把 `agent_session_task.failure_kind` 拓宽出 `REFUSED`/`POLICY_UNSUPPORTED`，让集群远端把机器拒绝按原语义回传而不是记成超时（PG 为 `V8`）；`V159` 给 `terminal_ticket.asset_id` 增加指向 `asset(tenant_id,id)` 的 `ON DELETE CASCADE` 外键并按 (租户, 用户, 过期时间) 加索引，支撑签发时的未消费票据上限（PG 为 `V9`）。
- 2026-12-09 · 构建触发器配置外键（**迁移 159 → 160**；路由/帧/动作/菜单/表/审计动词不变）· `sha256:b9c2ea8b7c28da08f8f8d17262b618ebda63f3c861784f65426e5638fecc8e21` · `V160` 给 `build_trigger.config_id` 增加指向 `build_config(tenant_id,id)` 的 `ON DELETE CASCADE` 外键：删除构建配置时其 bearer-token 触发器随行删除，不再留下指向空配置的公共入口（PG 为 `V10`）。SQLite 用表重建声明同一个键，并用触发器在没有 `PRAGMA foreign_keys` 的连接上保持同一语义；MySQL 先把 `tenant_id`/`config_id` 归一到父表同款 `utf8mb4_bin` 再加键，不删列。
- 2026-12-10 · 外部 MCP 服务与 AI 工具调用（**路由 332 → 342、动作 64 → 66、迁移 160 → 161、表 112 → 114、审计动词 195 → 201**；帧/菜单不变）· `sha256:55a1167317b7e066bf34d4b500043f0925f2400e1313aa290b49b77610937b48` · 新增租户动作 `MANAGE_MCP_SERVERS`（OWNER）与 `USE_EXTERNAL_MCP`（OWNER/OPERATOR，OBSERVER 不获得）；新增 `mcp_server` / `mcp_server_tool` 三方言表（PG 走 `V11`）与 10 条 `/api/v1/mcp-servers` 路由：分页列表、聊天选择器、详情、创建、更新、删除、连通测试、工具目录同步、工具审核与工具分页。Header 只以 AES-GCM 密文落库，AAD 绑定租户与 server id，管理详情只回 Header 名，不回值、掩码值或密文，并随凭证轮换重封；URL 走统一的网络守卫，默认要求 HTTPS 且无 userinfo/query/fragment，出站解析器逐地址校验并默认阻断内网、回环与云元数据地址，禁跟随重定向。工具必须由管理员显式审核为 `READ_ONLY` 且定义摘要未变才会进入模型，定义一变即回到 `PENDING`；每次运行把远程工具名映射为内部名（`mcp_s<serverIndex>_<prefix>_<sha>`），调用走 OpenAI function calling 与 ReAct 循环，硬上限为 8 轮 / 24 次调用 / 单结果 32000 字符，停止生成、浏览器断开与超时都会取消模型流与在途工具调用并释放租约；外部工具的写能力在 P0 不开放。审计动词 `mcp.server.create/update/delete/test`、`mcp.server_tool.review`、`mcp.tool.invoke`。
- 2026-12-10 · 知识库数据集与 AI/MCP 联动（**路由 342 → 347、租户动作 61 → 62、菜单 48 → 49、迁移 161 → 162（PG V11 → V12）、表 114 → 115、审计动词 201 → 204**；帧不变）· `sha256:a747dbd8dc86c27fd1299e112ac2931fb3a2c1a2494deb68db7729acc6616955` · 新增 `kb_dataset` 数据集层与 `dataset_id`，默认数据集迁移回填；新增 `USE_KB_SEARCH` 与知识库页菜单、5 条数据集/切片路由；聊天请求新增 `datasetIds`/`kbSearch`，C 注入与内置只读 `kb_search` 工具可共存，SSE 增加 `kb_trace`/`kb_sources`；审计动词 `kb.dataset.create/update/delete`。
- 2026-12-20 · 服务拆分交付 · 迁移新增 `V163`（`audit_service_chain`）· `sha256:fb4f28c3da9288979888c22f7cc09f51b19037c128cb4c0242bf99320470266b` · 各服务独立交付后补齐审计链服务列迁移；路由/帧/动作/菜单/表/审计动词其余面不变。
- 2026-12-20 · 服务拆分交付（补录）· 路由 347 → 348（`GET /api/v1/audit/trail`）· `sha256:a9abde60d538141c0eb6b19fc31e906cb4562b78c541f9cb6b6bd4708a0e15d7` · 拆分后的审计链服务列迁移与审计轨迹读取路由进入契约基线；其余面不变。
- 2026-12-22 · 审计读侧 outbox/读模型（**迁移 163 → 164（PG V13 → V14）、表 115 → 117**；路由/帧/动作/菜单/审计动词不变）· `sha256:6cb1fb00d4aaa5c0bc35f9722a5017fea65e76e4fba5235736fe669119639221` · 各服务在业务事务内把审计事件同时写入本地链与 `audit_outbox`；`audit-service` 通过幂等 relay 物化 `audit_read_event` 读模型，查询/核验/锚定改读读模型，不再直读写入方的链表。
- 2026-12-22 · 跨服务 saga 台账（**迁移 164 → 165（PG V14 → V15）、表 117 → 118**；路由/帧/动作/菜单/审计动词不变）· `sha256:fe36adfb58fad052604680011067053557de1a2128bbf70eefe13efe3744b1e9` · `V165`（三方言）新增 `saga_step`：跨服务写流程的步骤台账，按 (saga_id, step) 主键幂等追加；`SagaCoordinator` 顺序执行前向步骤，步骤失败时逆序补偿已提交步骤并记录 COMPENSATED/COMPENSATION_FAILED，补偿失败以 suppressed 附在原异常上、原异常照常抛出。另修正 MySQL `V74` 中保留字 `last_value` 的反引号转义，该迁移在 MySQL 上此前无法执行。
- 2026-12-25 · 契约基线表头清理（仅注释，七面表面不变）· `sha256:ed8fdf413d3626ff6eb5e600a3721479affd05b69e6817345715eaf9bafdb75f` · 移除 `contract-baseline.tsv` 首行的内部任务编号；内容行与各面计数未变。
- 2027-01-02 · 登录与操作日志来源 IP 归属地识别及多类型监控（**路由 348 → 358、迁移 165 → 168（PG V15 → V18）、表 118 → 123、审计动词 204 → 209**；帧/动作/菜单不变）· `sha256:b540b1caba0a22de3292054a275e7a88660e85e6a4f15edf0975d4b7b3cc2258` · `V166` 新增 `ip_geo_dataset`（平台级单行离线归属地数据集）与 `/api/v1/ip-geo` 三条路由（状态/手动导入/立即刷新，平台管理员专用，写 `system.ip_geo.import`/`system.ip_geo.refresh`）；审计读侧 `AuditEntry` 新增读时派生字段 `sourceIp`/`ipScope`/`ipLocation`（不落库、不入哈希），写操作请求的审计事件由请求过滤器绑定的对端地址自动补 `source=<ip>`。`V167` 放宽 `alert_channel` 的 provider CHECK 以加入 `FEISHU`（飞书机器人，消息体内 `timestamp`/`sign` 签名）。`V168` 新增 `monitor_item`、`monitor_item_channel`、`monitor_check`、`monitor_notification` 四表与 `/api/v1/monitor-items` 七条路由（`READ_ALERTS` 读、`MANAGE_ALERTS` 写，写 `alert.monitor.create`/`alert.monitor.update`/`alert.monitor.delete`），覆盖 HTTP、SSL 证书、端口、节点阈值、服务状态五类探测与检测历史、通知记录。

# Runbook：系统信息与强类型配置

**适用**：平台管理员；M11-2 / M13a-3。

## 1. 只读信息

`GET /api/v1/system/info` 返回 `version`、`database`、`instance`。这些值来自运行进程与 JDBC 元数据，不会写库。

## 2. 配置

只接受四个键：

| 键 | 约束 | 运行时消费者 |
|---|---|---|
| `site.name` | 1..64 可打印字符 | 暂无（登录页/外链未读取） |
| `site.base-url` | http/https，可为空 | 暂无 |
| `metrics.raw-retention-hours` | 1..168，默认 24 | `MetricHistoryCleanupScheduler` 每次清理读取 |
| `metrics.rollup-retention-days` | 2..30，默认 7 | 同上 |

```
PUT /api/v1/system/config
{"values":{"site.name":"Ops","site.base-url":"https://ops.example.com","metrics.raw-retention-hours":"24","metrics.rollup-retention-days":"7"}}
```

未知键、坏 URL、空名称、保留期越界都 400。写 `system.config.update`；未写的键回默认值（`LightningPom`、空串、24、7）。保留期在下一次每日清理生效，不要求重启；把 raw 调到 168 小时只影响清理，读面的 raw 窗口仍是最近 24 小时（5 分钟桶仍最多 7 天）。

## 3. 当前边界

- `site.name`/`site.base-url` 已持久化并可读，但**还没有运行时消费者**（登录页/外链尚未读取它）。
- 保留期是平台级，不按租户；没有任意 key-value，没有密钥类配置（密钥只走环境变量/文件）。

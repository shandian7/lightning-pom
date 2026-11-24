# Runbook：证书纳管与轮换

**适用**：平台管理员；M11-3 是证书/私钥的加密库存，不是 TLS 终止器。

## 1. 添加

`POST /api/v1/system/certificates`：

```json
{
  "name": "public-tls",
  "purpose": "TLS",
  "certificatePem": "-----BEGIN CERTIFICATE-----...",
  "privateKeyPem": "-----BEGIN PRIVATE KEY-----..."
}
```

服务解析 X.509 与 PKCS#8（RSA/EC/Ed25519），用签名挑战验证两者匹配；不匹配直接 400。证书与私钥分别用 `lightningpom.system.certificate-key` 封存；列表只回证书 PEM，**私钥永不出服务**。

## 2. 到期

列表的 `expiry` 是读取时算的：`EXPIRED`、30 天内 `EXPIRING_SOON`、其余 `VALID`。没有后台提醒任务；请外部监控按这个读面排期。

## 3. 轮换

1. 先添加新证书（新名字）；
2. 在部署层把 TLS/签名切换到新证书；
3. 验证新证书生效；
4. 删除旧行（`DELETE /api/v1/system/certificates/{id}`）。

删除只删库存行；不会动部署层正在用的文件。平台没有“更新/轮换”接口，轮换就是“加新、切部署、删旧”。

## 4. 当前边界

- 不校验证书链/信任锚；
- 不自动签发（ACME）、不生成 Nginx 配置；
- 私钥匹配用签名挑战，不等于证书链可信；
- 未配 `lightningpom.system.certificate-key` 时接口 503。

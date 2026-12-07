# Runbook：备份与恢复

**适用**：平台管理员；M11-1 的备份表与 staging 恢复。**不适用**：MySQL/PostgreSQL 一致性快照（当前明确不支持，见文末）。

## 1. 前置

- `lightningpom.system.backup-key`：32 字节 Base64，独立于资产 keyring。丢失它等于丢失所有备份。
- `lightningpom.system.backup-dir`：备份目录，默认 `backups`；必须可写且有足够空间。
- 平台管理员会话；备份接口是 platform admin only。

## 2. 创建

```
POST /api/v1/system/backups
{"note":"before-upgrade-2026-11-17"}
```

服务做一致性快照（SQLite `VACUUM INTO`）、写 manifest、ZIP、AES-256-GCM 封存，记录 SHA-256。响应里的 `status=READY` 才表示可用。**不要**只看到 201 就当成功。

## 3. 校验

```
GET /api/v1/system/backups
```

核对 `sizeBytes`、`sha256`、`createdAt`。文件是 `<id>.lightningpombak`；不要手工改名或移动，行里的路径是恢复时读的。

## 4. 恢复（停机）

> 本节的接口恢复只覆盖 SQLite/standalone。cluster（MySQL 或 PostgreSQL）没有平台侧快照，按
> [MySQL / PostgreSQL 备份](mysql-backup.md) 取 dump，并在同一停机窗口里导入。

1. 先对**当前**库再做一次备份；
2. `POST /api/v1/system/backups/{id}/restore`；
3. 平台解密、校验 SHA-256、解到 `backups/restore/<id>/`，写 `RESTORE-REQUIRED.txt`，返回 `restartRequired=true`；
4. **停平台**；
5. 用 staging 里的 SQLite 文件替换实例库（cluster 则导入运维自己的 `mysqldump` / `pg_dump` 产物）；
6. 启动平台，确认 schema/健康/审计链自检；
7. 验证关键读面后，再删除 staging。

**平台不会热替换运行中的数据库**。任何“恢复接口返回 200 就继续跑”的做法都不在本 runbook 内。

## 5. 删除

`DELETE /api/v1/system/backups/{id}`，会删行和文件，写 `system.backup.delete`。删除前确认已有更新的可用备份。

## 6. 当前边界

- MySQL 或 PostgreSQL 快照返回 409（`SYSTEM_BACKUP_UNSUPPORTED`）：请用运维的 `mysqldump` / `pg_dump` 或一致性快照，并自行加密保存；平台不代跑。
- 没有定时备份、保留策略、下载/上传、对象存储 UI。
- 恢复演练必须在维护窗口执行；自动化只覆盖“创建→解密→staging”round-trip。

# Runbook：MySQL / PostgreSQL 备份（集群形态的升级前置）

**适用**：集群形态（MySQL 或 PostgreSQL）的运维，**升级前**必须做的那份备份。
**不适用**：单机 SQLite（那由平台自己的备份表负责，见 `docs/runbooks/backup-restore.md`）。

## 1. 为什么需要它

升级执行器在换 `current` 指针之前会要一份备份（见 `docs/runbooks/upgrade-rollback.md`）。
指针换过去之后，新版本带的 contract 半迁移**不能靠把指针换回来撤销**——回滚只能靠恢复数据库。
所以这条命令不是可选步骤，它是 `lightningpom.upgrade.backup-command` 要指向的东西。

## 2. 前置

- MySQL 客户端（`mysqldump`）在跑命令的那台机器上可用。
- 一份**只给备份用的**凭据文件，权限 `0600`，路径与内容都不能进版本库：

  ```
  # /etc/lightningpom/backup.cnf
  [client]
  host=127.0.0.1
  port=3306
  user=lightningpom_backup
  password=<备份账号口令>
  ```

  账号只需 `SELECT`、`SHOW VIEW`、`TRIGGER`、`LOCK TABLES`、`RELOAD`（无 `--single-transaction` 之外的写权限）。
- 备份目录可写且有空间：**至少为库大小的两倍**（dump 期间还会有 binlog 与临时空间）。下面脚本用自己的
  `MYSQL_BACKUP_DIR`（默认 `/var/backups/lightningpom`）；它与平台的 `LIGHTNINGPOM_SYSTEM_BACKUP_DIR`
  无关，后者是平台备份接口的目录，两者不要混用同一个值。

## 3. 取备份

```bash
#!/usr/bin/env bash
set -euo pipefail
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
OUT="${MYSQL_BACKUP_DIR:-/var/backups/lightningpom}/mysql-${STAMP}.sql.gz"
mkdir -p "$(dirname "$OUT")"

mysqldump \
  --defaults-extra-file=/etc/lightningpom/backup.cnf \
  --single-transaction \
  --quick \
  --routines --triggers --events \
  --set-gtid-purged=OFF \
  --databases lightningpom_cluster \
  | gzip -1 > "$OUT"

test -s "$OUT"
echo "$OUT"
```

几个参数不是装饰：

- `--single-transaction`：InnoDB 上取一致快照，**不锁表**。少了它，备份期间控制面的写会阻塞。
- `--quick`：逐行读取而不是整表装进内存。
- `--set-gtid-purged=OFF`：否则恢复到另一实例时会被 GTID 拒绝。
- `--defaults-extra-file`：口令进的是文件，不是命令行——`ps` 看不见。

## 4. 接进升级流程

```yaml
lightningpom:
  upgrade:
    backup-command: /opt/lightningpom/bin/mysql-backup.sh
    require-backup: true        # 默认就是 true；写出来是为了让下一个人看见
    backup-timeout-seconds: 900
```

**脚本最后一行必须打印产物路径**：执行器把那一行记成"这次升级是对着哪个产物做的"，
经 `run/upgrade-result.json` 带到已完成的 job 行上。不打印的话，job 上只会写"命令报告成功"。

## 5. 验证

- 退出码 0 **且** 文件非空（脚本里的 `test -s` 就是干这个的）；
- `gzip -t "$OUT"` 通过；
- 每周至少做一次**恢复演练**：把 dump 灌进一个临时库，比对行数。没有演练过的备份，只是一份文件。

## 6. 恢复（回滚预案）

```bash
# 1. 停平台（否则写会丢）
# 2. 确认要恢复到的 dump
gzip -t /var/backups/lightningpom/mysql-20261121T041500Z.sql.gz
# 3. 灌回去
gunzip -c /var/backups/lightningpom/mysql-20261121T041500Z.sql.gz | mysql --defaults-extra-file=/etc/lightningpom/backup.cnf
# 4. 起平台，确认 /actuator/health 为 UP
```

**边界，写清而不是留白**：这份 dump 只含数据库。`releases/` 目录、`current` 指针、
`run/upgrade-result.json` 都不在里面——恢复数据库之后，指针要单独改回上一版（见
`docs/runbooks/upgrade-rollback.md`）。

## 7. 本地恢复演练记录

2026-11-29 在隔离的 MySQL 26.10 实例上完成一次 `mysqldump --single-transaction` → gzip → 导入临时库演练：

- `gzip -t` 通过；源库与恢复库均为 137 个 Flyway 迁移。
- 数据-only dump 的 SHA-256 两侧均为 `cd185ddb18f3803dcc40449072ae6755b29b8d7511f5a6a9b8ff21628c918f56`。
- schema dump 去除 MySQL 自动省略的继承字符集声明后逐字相同；原始文本 checksum 不应直接比较，因为目标库会省略与库默认字符集相同的 `CHARACTER SET utf8mb4`。

该记录证明备份/恢复链路可用，不替代生产维护窗口中的真实恢复演练。

## 8. PostgreSQL 集群形态

PostgreSQL 的升级前置备份走同一个 `lightningpom.upgrade.backup-command` 契约，仓库提供
`tools/postgres-backup.sh` 直接作为该命令指向的脚本。凭据放在 `PGPASSFILE`（权限 `0600`）里，不要写进命令行：

```bash
PGPASSFILE=/etc/lightningpom/pgpass \
PG_BACKUP_DIR=/var/backups/lightningpom \
PG_DATABASE_URL='postgresql://lightningpom_backup@127.0.0.1:5432/lightningpom_cluster' \
  tools/postgres-backup.sh
```

```yaml
lightningpom:
  upgrade:
    backup-command: /opt/lightningpom/bin/postgres-backup.sh
    require-backup: true
```

脚本把进度写到 stderr，stdout 只打印最终产物路径（执行器把它记成这次升级对应的备份），退出码非 0 表示没有可用备份。
`--format=custom` 让 `pg_restore` 可以选择性恢复，也保留压缩。

- 恢复是 `pg_restore --clean --if-exists --no-owner --no-privileges --dbname=… "$OUT"`，同样必须先停平台。
- 目标库要先有 pgvector 扩展（`CREATE EXTENSION IF NOT EXISTS vector`）；`pg_dump` 带的是扩展声明，
  不会替你安装系统包。
- 与 MySQL 一样，这份 dump 只含数据库；`releases/`、`current` 指针与 `run/upgrade-result.json` 要按
  [升级与回滚](upgrade-rollback.md)单独恢复。

### 8.1 自动演练

`tools/postgres-restore-drill.sh` 在一次性 `pgvector/pgvector:pg17` 容器上跑完整往返（需要 Docker 与主版本 ≥ 17
的 `pg_dump`/`pg_restore`/`psql`）：建带 `vector(3)` 列与审计表的小库 → 调 `tools/postgres-backup.sh` 生成
custom-format dump → 用 `pg_restore --clean --if-exists --no-owner --no-privileges --exit-on-error` 导入新库 →
比对两张表的行数与内容指纹 → 检查 pgvector 扩展存在。容器与临时 dump 退出时清理（`DRILL_KEEP=1` 可保留现场）。

```bash
bash tools/postgres-restore-drill.sh
```

2026-12-28 本地实测：`PostgreSQL restore drill PASS`，dump 3,172 bytes，源库与恢复库指纹一致
（`3:2:a20d491c19ac975b99373ac849407d5a:d8155a6340c32da6e17a8c4dc2cbb803`），pgvector 1.0.0。该演练覆盖
dump/restore 通道与备份脚本契约，不替代生产维护窗口中的真实升级演练。

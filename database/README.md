# 数据库初始化说明

已提供 MySQL 8 可执行的迁移脚本：[V1__initialize_medication_reminder_schema.sql](migrations/V1__initialize_medication_reminder_schema.sql)，它是**唯一数据源**，同时服务于两种方式：

1. **Flyway 自动执行（推荐）**：后端 `pom.xml` 在构建时把 `database/migrations/*.sql` 复制到 classpath 的 `db/migration/`，应用启动时由 Flyway 自动执行。配合 JDBC 参数 `createDatabaseIfNotExist=true`，全新环境无需任何手工操作。
2. **Navicat 等工具手工执行**：请先建好独立数据库并选择目标库，V1 在当前连接库中建表。建议由应用统一执行后续版本。

两种方式可以共存：后端已配置 `baseline-on-migrate: true` + `baseline-version: 1`，若库中已存在手工建好的表，Flyway 会把当前结构 baseline 到版本 1 并跳过 `V1`，不会重复建表报错。

> 维护约定：**不要再把 SQL 复制到 `backend/src/main/resources/db/migration/`**，直接在本目录新增版本化脚本（如 `V2__xxx.sql`）即可，构建时会自动打包。

迁移顺序如下：

1. 账号、角色、机构、医生资质、会话。
2. 用药档案、家庭关系、照护授权、医患关系。
3. 药品、分类版本、说明书、特殊药品目录。
4. 医嘱、医嘱版本、审核记录、证明索引。
5. 用药计划、提醒任务、服药记录。
6. 告警、告警处置、审计、登录日志。
7. AI 对话、消息、来源和引用。

所有主表使用逻辑状态字段和审计字段；医嘱版本、服药记录、告警和审计日志不得物理删除。

## V60 升级说明

先备份目标库、校验恢复，在隔离副本启动新后端，核对 Flyway 历史及数据再部署。空库在目标连接库执行 V1。V28 仅在引用的演示药品已存在时插入关联。应用通过 LegacyMigrationConfiguration 识别历史 V1、V28 的原始校验值，只对已成功安装旧脚本的库使用 db/legacy 中的对应原件做校验。请随包保留这两个资源。不要直接用未加载该配置的独立 Flyway 命令升级旧库，不改写历史校验值，不跳过验证。

V56 为照护权限，V57 为通知软删除及索引，V58 为单会话退出摘要和 UTC 到期时间，V59 为档案药品的适用人群及用法用量摘录。两个字段均允许空。V60 为公告新增可空的称呼和署名，历史公告无需补写。若升级失败，停止新版本写入，保留出错现场并用已验证的升级前备份在独立库恢复、核验后切回旧版本。请勿在已有业务数据上执行清库或直接删除列。

## 目录分工

| 目录 | 内容 | 用途 |
|---|---|---|
| `migrations/` | 增量迁移脚本（`V1__`、`V2__`…） | 后端启动时由 Flyway 自动执行；**改结构必须新增版本，不要改历史脚本** |
| `backup/` | 完整导出文件（结构 + 数据） | 提交毕设、换机还原、答辩演示 |

## 导出（backup/）

```powershell
cd database\backup
& "C:\Program Files\MySQL\MySQL Server 8.4\bin\mysqldump.exe" -u root `
  --default-character-set=utf8mb4 --databases medremind `
  --result-file=medremind-YYYY-MM-DD.sql
```

导出文件自带 `CREATE DATABASE` / `USE`，可独立导入。

### 导入说明

`backup/` 下的导出文件使用 `--skip-add-drop-table` 导出，**不含任何 `DROP` / 删除语句**，内容只有 `CREATE DATABASE`、`CREATE TABLE` 与 `INSERT`：

- 导入到干净环境：直接执行即可；
- 导入到已有同名表的库：会因为 `Table already exists` 中止——**这是安全的失败，不会破坏已有数据**；要重建请先删库或用另一个库名；
- 如果确实需要"覆盖式还原"（含删除重建），去掉 `--skip-add-drop-table` 重新导出即可。

> 提示：默认的 `mysqldump` 会带 `DROP TABLE IF EXISTS`（用于保证可重复导入），那种文件导入现有库会先删表，务必确认导入目标。

### 数据库本体在哪里

**不在本目录，也不应放进项目目录**：

```
C:\Users\Public\mysql-data\medremind\     34 个 .ibd 文件，4.95 MB，由 MySQL 服务独占管理
```

`.ibd` 是二进制表空间文件，无法拷给他人导入、不能手工改动；提交与移交一律使用 `backup/` 下的 `.sql`。

# 后端基础模块

当前实现范围：认证、JWT、密码 BCrypt、统一错误响应、基础角色初始化、健康检查、OpenAPI 页面；用药档案、计划、提醒、Quartz 调度与预警、统计导出、受控 AI 问答、AES-256 敏感字段加密与可切换缓存。

## 启动前配置

1. 数据库迁移已由 Flyway 接管（见下节），首次启动会自动建库建表，无需再手工执行 SQL。
2. 在 PowerShell 配置本次会话变量：`$env:DB_PASSWORD='你的MySQL密码'`。
3. 可选：设置不少于 32 个字符的 `$env:JWT_SECRET`。
4. 在本目录运行：`mvn '-Dfile.encoding=UTF-8' -s .mvn/settings.xml spring-boot:run`。

服务默认地址：`http://localhost:8080`；接口文档：`http://localhost:8080/swagger-ui/index.html`。

`.mvn/settings.xml` 将 Maven 依赖缓存放在工作区的 `work/m2`，避免使用当前机器无写权限的全局缓存目录。

> 在 IntelliJ IDEA 中运行时，请在 Run Configuration 的 Environment variables 里配置 `DB_PASSWORD`，并注意**修改代码后要重启该运行配置**，否则运行的仍是旧 class。

## 数据库迁移（Flyway）

- 迁移脚本唯一存放在 `../database/migrations/`，由 `pom.xml` 在构建时复制到 classpath 的 `db/migration/`，不需要维护两份 SQL。
- 配合 `spring.datasource.url` 中的 `createDatabaseIfNotExist=true`，全新环境可以直接启动：数据库不存在则自动创建，表不存在则执行 `V1` 建表。
- 已配置 `baseline-on-migrate: true` + `baseline-version: 1`：如果库已经用 Navicat 手工建过表，Flyway 会把现有结构 baseline 到版本 1 并跳过 `V1`，不会重复建表。

## 错误响应约定

统一响应体 `{code, message, traceId, details}`，状态码映射如下：

| 场景 | 状态码 | code |
|---|---|---|
| 参数校验失败 | 400 | `VALIDATION_ERROR` |
| 请求体不是合法 JSON | 400 | `INVALID_BODY` |
| 未登录 / 令牌失效 | 401 | `UNAUTHORIZED` |
| 无权限 | 403 | `FORBIDDEN` |
| 接口不存在 | 404 | `NOT_FOUND` |
| 请求方法不支持 | 405 | `METHOD_NOT_ALLOWED` |
| 用户名已存在、唯一键冲突 | 409 | `USERNAME_EXISTS` / `DATA_CONFLICT` |
| Content-Type 不支持 | 415 | `UNSUPPORTED_MEDIA_TYPE` |
| 其他未预期异常 | 500 | `INTERNAL_ERROR` |

约定：**未实现的接口必须返回 404**，前端据此判断"接口尚未实现"并切换到演示数据；若返回 500，前端不会降级。所有 500 会以 `traceId` 为关键字记录 ERROR 日志与完整堆栈。

`logging.charset.console/file` 已显式设为 UTF-8，避免 Windows 控制台默认 GBK 造成的日志中文乱码。

## 已提供接口

- `POST /api/v1/auth/register`：注册普通用户并返回令牌。
- `POST /api/v1/auth/login`：登录并返回令牌。
- `POST /api/v1/auth/logout`：注销（刷新令牌撤销表启用后实现具体逻辑）。
- `GET /api/v1/me`：携带 Bearer 令牌查询当前用户。
- `GET /api/v1/health`：健康检查。

家庭授权、用药计划、提醒、服药记录与 AI 问答均已实现，并对小程序与 Web 用户端开放；医生资质、医嘱与特殊药品相关接口已下线（迁移 `V27__retire_doctor_role.sql`），访问返回 404。`/api/v1/admin/**` 仅管理员可调用，小程序与 Web 共用其余业务接口。

开题查缺补漏新增接口（详见 [REST API 清单](../docs/api-contract.md)）：

- `POST /api/v1/plan-imports/extract-text`、`POST /api/v1/ai/transcriptions`
- `GET /api/v1/medicines/barcode/{code}`、`GET /api/v1/medicines/interactions`、`GET /api/v1/medicines/{id}/interactions`
- `GET /api/v1/statistics`、`GET /api/v1/statistics/expiring`、`GET /api/v1/statistics/export`

## 权限边界（角色鉴权）

**后端是唯一的权限边界**，前端路由守卫只负责交互体验——否则任何人拿到一个普通用户的令牌就能直接调用管理员接口。

- `SecurityConfig` 已开启 `@EnableMethodSecurity`，并按权限矩阵在**路径级**落地：
  `/api/v1/admin/**` 要求 `hasRole('ADMIN')`；已登录但不是管理员的请求由 `accessDeniedHandler` 以 403 `FORBIDDEN` 返回。
- 角色由 `JwtAuthenticationFilter` 从数据库加载并映射为 `ROLE_<code>`；`BootstrapDataConfiguration` 初始化 `USER`（普通用户）、`GUARDIAN`（家属）与 `ADMIN`（管理员）三个角色代码。`DOCTOR` 已随 V27 迁移撤销，不再是有效角色。
- 其余端点默认「登录即可访问」，再由服务层做数据归属与照护授权校验。客户端只有微信小程序（用户与家属）与 Web 管理后台（管理员）两套，医生相关接口不属于任何客户端契约。

回归测试 `AdminAuthorizationTests` 覆盖三种情况：未登录访问管理员路径返回 401、普通用户返回 403、普通用户访问自己的端点不受影响。

```powershell
mvn -s .mvn/settings.xml -B '-Dfile.encoding=UTF-8' '-Dtest=AdminAuthorizationTests' test
```

> `/admin/**` 的业务接口本身尚未实现：请求会先通过鉴权，再由 404 兜底（前端据此降级为演示数据）。实现管理员功能时，把新 Controller 放在该路径下即可自动受保护。

## 受控 AI 问答

已实现的接口：`POST /api/v1/ai/ask`、`GET /api/v1/ai/conversations`、`GET /api/v1/ai/conversations/{id}`、`POST /api/v1/ai/suggestions/{id}/apply`。

执行顺序固定为：**登录鉴权 → 安全边界拒答 → 授权数据检索 → 模型调用 → 落库与审计**。

### 三种 provider 模式

| `AI_PROVIDER` | 行为 |
|---|---|
| `none`（默认） | 不调用任何模型，直接返回"暂时无法回答"并写审计；不会用模型常识编造 |
| `ollama` | 本地模型，数据不出本机，可离线演示 |
| `external` | 外部 API（OpenAI 兼容协议），密钥从环境变量或项目根目录 `.env.launcher` 读取 |

启用本地模型（4GB 显存建议 3B 级）：

```powershell
ollama pull qwen2.5:3b
$env:AI_PROVIDER='ollama'; $env:OLLAMA_MODEL='qwen2.5:3b'
```

启用外部 API：

```powershell
$env:AI_PROVIDER='external'
$env:AI_API_BASE_URL='https://api.deepseek.com'
$env:AI_API_MODEL='deepseek-flash'
$env:AI_VISION_MODEL='deepseek-flash'
$env:AI_API_KEY='你的Key'
```

图片问答复用 OpenAI 兼容的 `chat/completions`（`image_url` 内容块）；语音输入走独立的 `POST {AI_API_BASE_URL}/v1/tools/asr`（multipart 的 `file` 字段，16 位 PCM WAV 或 Ogg Opus，≤8MB/120 秒）。语音转写结果只回填输入框，由用户核对后再调用 `/ai/ask`。

> **配置放在哪里**：后端启动时会通过 `spring.config.import` 自动读取项目根目录的 `.env.launcher`（IDEA 里直接 Run 也生效，不必先设一遍环境变量）。改完必须重启后端，已运行的进程不会热加载。
>
> 启动日志里有一行 `受控问答 provider=external（...，密钥已配置/未配置）`。如果这里显示"未配置"，问答接口只会返回固定文案 `本系统当前未配置问答模型…`，与模型本身是否可用无关——先看这一行，再去查 Key 和余额。

### 已实现的安全约束

- 诊断、剂量调整、停药换药、处方类问题**在调用模型之前**直接拒答，`refusalReason=OUT_OF_SCOPE`
- 只检索当前账号**被授权**的档案（本人 / 照护授权 / 有效医患关系）；管理员数据不参与问答
- 只使用**已审核来源**：已审核医嘱版本、已发布说明书、已生成提醒
- 没有任何已审核资料时**不调用模型**，返回固定说明，避免编造
- 模型只能返回文本，**不写业务数据**；建议必须由用户确认后走普通提醒表单
- 每次请求都写 `audit_logs`（动作、结果、原因、provider）

### 落库说明

- 产生模型回答时写 `ai_conversations` / `ai_messages` / `ai_sources` / `ai_citations`
- **拒答只写 `audit_logs`**：`ai_conversations.provider` 的 CHECK 只允许 `EXTERNAL_API` / `OLLAMA`，拒答时并没有真实模型参与，因此不落对话表
- 账号没有个人档案、仅依据公共说明书回答时同样不落对话表（`ai_conversations.profile_id` 非空）

### 相关环境变量

| 变量 | 默认值 |
|---|---|
| `AI_PROVIDER` | `none` |
| `AI_TIMEOUT_SECONDS` | `30` |
| `AI_MAX_CONTEXT_CHARS` | `4000`（限制进入提示词的授权资料长度） |
| `OLLAMA_BASE_URL` / `OLLAMA_MODEL` | `http://localhost:11434` / `qwen2.5:3b` |
| `AI_API_BASE_URL` / `AI_API_PATH` / `AI_API_MODEL` / `AI_API_KEY` | 空 / `/chat/completions` / 空 / 空 |
| `AI_VISION_MODEL` | 空（为空时图片问答明确拒答，不会用文本模型硬答） |
| `AI_SPEECH_PATH` | `/v1/tools/asr`（语音转写路径，与对话接口分开） |

> 当前业务表（药品、说明书、医嘱、提醒）为空，因此问答会如实回答"没有可依据的已审核资料"。要看到有内容的回答，需要先有业务数据（实现业务模块，或导入虚构演示数据）。

## 调度与预警（Quartz）

`pom.xml` 引入 `spring-boot-starter-quartz`，`application.yml` 用 `job-store-type: memory`（RAMJobStore，不建 `QRTZ_*` 系统表）。`QuartzConfig` 注册四个 JobDetail + Trigger，`AutowiringSpringBeanJobFactory` 让 Quartz 创建的 Job 能注入 Spring Bean：

| Job | 周期 | 调用 |
| --- | --- | --- |
| `ReminderDeliveryJob` | 30 秒 | `ReminderDeliveryScheduler.deliverDue()`：到点站内消息 + 可选短信 |
| `MissedDoseAlertJob` | 5 分钟 | `ReminderAlertService.scanMissedDoses()`：漏服两阶段处理（默认原定时间 + 30 分钟只预警不改状态、+ 60 分钟自动标记 `MISSED` 并追加 `SYSTEM` 记录，含今天、标记后可补记且原记录保留），向本人、主要联系人与授权家属发通知 |
| `ExpiryAlertJob` | 6 小时 | `ReminderAlertService.scanExpiring()`：有效期不足 30 天预警 |
| `PlanImportCleanupJob` | 每天 | `PlanImportService.discardStaleDrafts()`：把超过 7 天未确认的 `PENDING` 草稿置为 `DISCARDED` 并清空原文/图片，`CREDENTIAL` 认证材料除外；避免含 `MEDIUMBLOB` 原图的孤儿草稿永久留库 |

`ReminderAlertService` 用 `reminder_alerts(user_id, alert_type, dedupe_key)` 唯一键去重，保证同一件事只提醒一次；家属名单来自 `family_relations` + 细粒度 `care_authorizations`。测试环境通过 `spring.quartz.auto-startup=false` 关闭周期任务。

## 敏感字段加密与缓存

- `CryptoService`：AES-256-GCM，密文带 `v1:` 前缀 + 随机 IV；历史明文直接可读、下一次写入自动转密文，不需刷全表；解密失败返回空串而不是抛异常（一条渠道数据坏了不该拖垮提醒列表）。`ReminderChannelService` 写手机号前加密，`ReminderDeliveryScheduler` / `ReminderAlertService` 发短信前解密并校验号码格式。
- `spring-boot-starter-data-redis` + `@EnableCaching`；`MedicineService.list()` 加 `@Cacheable("medicineCatalog")`。**默认 `CACHE_TYPE=simple`**，避免本机未启动 Redis 时药品目录查询失败；部署设 `CACHE_TYPE=redis` 才切换。

## 相互作用知识库与统计

- `medicine_interactions` / `medicine_allergens`（V28）带 `source_title` + `source_version`，`InteractionService` 做在服药品两两比对与过敏史文本匹配，结果注入 AI 上下文（`AiAuthorizedContextRepository`）并在药品详情、计划录入页显示风险卡；`AiSafetyRules` 明确「资料不足不等于安全」。
- `StatisticsService`：按时服药率 = 已服 ÷（已服 + 漏服），跳过/待确认不进分母，延后谱系按一个剂次归并且**终态优先**；消耗量按 `剂量 × 每日次数 ÷ 间隔天数` 估算，未登记库存不显示为 0；`GET /statistics/export` 导出 UTF-8 BOM 的 CSV。所有统计接口按档案重新鉴权。

## 新增环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `APP_CRYPTO_KEY` | 空（用开发默认密钥并告警） | 生产必须设置 ≥32 字符随机串或 32 字节 Base64 |
| `APP_ENV` | `dev` | 设为 `prod` 时禁止 mock 短信/实名，且要求微信 AppID/AppSecret，否则启动失败 |
| `SMS_PROVIDER` | `mock` | 演示短信通道每次随机生成六位验证码；生产改 `gateway` 并配置 `SMS_GATEWAY_URL/TOKEN` |
| `WECHAT_APP_ID` / `WECHAT_APP_SECRET` | 空 | 小程序 `code2session`；未配置时用稳定 `deviceId` 派生模拟 openid（仅演示） |
| `REALNAME_PROVIDER` / `REALNAME_GATEWAY_URL` / `REALNAME_GATEWAY_TOKEN` | `mock` / 空 / 空 | 实名核验通道；生产改 `gateway` |
| `JWT_EXPIRATION_SECONDS` | `604800` | 小程序登录态 7 天；改密递增 `session_version` 仍会让旧令牌失效 |
| `CACHE_TYPE` | `simple` | 设 `redis` 才启用 Redis 缓存 |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `localhost` / `6379` / 空 | 仅 `CACHE_TYPE=redis` 时使用 |
| `QUARTZ_ENABLED` | `true` | 设为 `false` 可停掉周期调度 |
| `REMINDER_AUTO_MISSED_ENABLED` | `true` | 自动标记漏服总开关；`false` = 只预警、不改状态 |
| `REMINDER_MISSED_WARNING_MINUTES` | `30` | 默认漏服预警阈值：原定时间 + N 分钟只发通知、不改任务状态 |
| `REMINDER_MISSED_WINDOW_MINUTES` | `60` | 默认自动标记漏服阈值（沿用旧键兜底） |
| `REMINDER_AUTO_MISSED_LOOKBACK_HOURS` | `25` | 自动标记扫描的回溯小时数，更早的超时剂次不回填 |
| `REMINDER_EXPIRY_ALERT_DAYS` | `30` | 有效期预警提前天数 |
| `AI_VISION_MODEL` / `AI_SPEECH_PATH` | 空 / `/v1/tools/asr` | 图片理解模型与独立 ASR 路径 |

上述两个阈值只是服务端默认值，用户可在小程序「我的→漏服提醒设置」按用户级自定义（5~1440 分钟，强制自动标记 > 预警）；自动标记按档案有效负责人取值、预警按各收件人自己的取值，判定起点为谱系根的原定时间。

迁移补充：`V27__retire_doctor_role.sql` 撤销医生角色；`V28__close_proposal_gaps.sql` 增加病史/过敏史、药品条码、计划剂量/库存/有效期、相互作用与过敏原表、告警去重表，并把 `user_reminder_channels.phone` 扩宽到 `VARCHAR(255)` 以容纳密文；`V29__plan_draft_lifecycle_and_pause.sql` 给 `plan_imports` 增加 `status` / `discarded_at` / `updated_at`、给 `medication_plans` 增加 `paused_at`，支撑草稿列表/恢复/丢弃与计划暂停/恢复；`V37__miniprogram_phone_wechat_realname.sql` 为小程序账号体系增加手机号、微信 openid、实名认证字段与 `sms_verification_codes` 表。H2 测试 schema `src/test/resources/isolation-schema.sql` 与之保持同步。

小程序手机号登录、微信绑定与实名认证的完整流程、演示数据与答辩说法见 `docs/小程序手机号登录与实名认证.md`。

## 本地校验

```powershell
mvn -q -o test                 # 测试以实际运行为准
mvn -q -o compile -DskipTests # 离线编译
```

新增单元测试：`CryptoServiceTest`（加解密往返、历史明文兼容、幂等、换密钥软失败、随机 IV、Base64 密钥）、`StatisticsServiceTest`（依从率分母、延后谱系归并、未登记库存、预计可用天数、有效期窗口、CSV BOM/表头/免责声明）、`ProfileUpdateTests`（病史/过敏史空串清空 vs `null` 不修改）、`PlanDraftAndPauseTests`（草稿列表/恢复/丢弃脱敏、已丢弃不可复活、已确认幂等、暂停作废与恢复排期、越权与重复状态 409）、`ReminderCalendarStatusTests`（延后链终态优先）。`src/test/resources/application.properties` 关闭周期调度与投递，测试用 H2 内存库；仓库里的 `BASE_SQL` 与库存聚合查询已改为在 Java 侧解析 `schedule_rule` JSON，兼容 H2，避免 MySQL 专用 `JSON_EXTRACT` 在测试库报错。

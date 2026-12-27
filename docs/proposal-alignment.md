# 开题报告与项目功能对照

对应题目：**基于 Spring Boot 的家庭用药智能问答提醒系统设计与实现**。

## 客户端与角色

- **毕设客户端为微信小程序**：小程序（`miniprogram/`，原生 WXML / WXSS / JS）是普通用户与家属的唯一客户端，注册、建档、提醒、服药记录、家庭照护、智能问答、家庭照护授权与改密均在此完成。
- **Web 端仅保留管理员后台**：`/admin/**`（概览、安全告警、用户管理、审计日志，以及药品资料、分类版本、相互作用、公告管理、问答审核）只对 `ADMIN` 开放；后端 `/api/v1/admin/**` 校验 `ROLE_ADMIN`。`frontend/` 只含管理后台，原用户业务页面已全部删除。管理员四项职责（药品资料维护、知识条目维护、问答内容审核、公告发布）已与开题要求对齐。
- 角色仅有**普通用户**、**家属（照护授权）**和**管理员**。家属不是独立账号类型，而是普通账号通过邀请码取得照护授权后的身份；授权可细化到查看档案、查看提醒、确认服药等，并可随时撤销。
- 系统**不设医生、审核医生账号**，也不存在医生工作台或医嘱审核入口；`DOCTOR` / `REVIEW_DOCTOR` 角色由 `V27__retire_doctor_role.sql` 撤销，相关接口、代码与数据表由 `V31__drop_legacy_doctor_tables.sql`、`V32__remove_doctor_schema_and_add_plan_invitations.sql` 彻底删除。

## 家庭与照护

- 家庭邀请：档案本人在小程序「家庭与照护」中选择档案、填写称呼与关系，生成 `FAM-XXXXXXXX` 邀请码；对方在小程序输入邀请码认领并接受后建立照护关系。
- 照护申请（反方向）：家属也可主动发起——输入档案主人的手机号或登录用户名，申请直接投递到对方消息中心；档案主人点开消息、选择共享的档案，并决定是否授予「代为建立用药计划」，授权自审批通过时生效（全程不需要抄写或输入任何码）。家属还可附上一份自己代写的「被照护型」用药档案，档案主人同意后，该档案（含目录内的药品资料）会复制一份到本人账号并成为其「本人型」档案，原件仍留在代写人账号；若本人账号已有本人型档案则拒绝接收，避免一个账号出现两份本人档案。两个方向都在服务端校验处置人身份，客户端只按 `myRole` 展示按钮。
- 照护授权：按能力逐项下发，撤销后立即失去对应权限；后端每次请求重新校验。
- 家属代录：家属先在「家庭与照护」发起照护申请，对方在消息中心同意并勾选「允许代为建立用药计划」后，家属即可从已授权家人中选择接收档案，把用药计划（处方药与非处方药均可）直接推送到对方消息中心；对方确认后才写入其档案。代录人不获得其他档案、记录或问答内容的访问权，也不需要计划码或邀请码。

## 用药计划录入

- 本人在小程序「新建用药提醒」中从药品目录选择药品，填写用量、服药时间、开始日期、持续天数与间隔，系统据此生成计划与提醒任务；处方药与特殊管理药品不开放创建入口，仅保留说明书查阅。
- 家属可在照护授权生效后把用药计划直接转交给被照护人，接收人在消息中心确认后才落库。
- 计划与提醒的每一次变更都写入审计日志，记录操作人、对象与结果。

## 智能问答

- 小程序「AI 助手」只查询已授权的业务资料与说明书条目，回答附来源引用。
- 超出资料范围的问题明确拒答，不诊断、不开方、不调整剂量、不判断补服。
- **可核对来源的本地药品知识库**：`medicine_interactions`（相互作用对象、风险等级、摘要、建议、来源标题与版本）与 `medicine_allergens`（药品→常见过敏原说法），由 `InteractionService` 对当前档案在服药品两两比对，并把过敏史自由文本与过敏原映射匹配；结果既用于药品详情、计划录入前的风险提示，也通过 `AiAuthorizedContextRepository` 注入问答上下文。**未检索到相互作用不等于可以同服**，资料不足时提示词强制说明并建议与医生/药师核对（`AiSafetyRules`）。
- **外部模型**：沿用 OpenAI 兼容的 Chat Completions 接口；`AI_VISION_MODEL=deepseek-flash` 支持图片理解，**语音不是对话模型的输入**，走独立 `POST /api/v1/ai/transcriptions`（ASR）先转文字、由用户核对后再发。密钥通过环境变量或本机 DPAPI 密文注入，不写入仓库。
- **保存历史**：`ai_conversations` / `ai_messages` 支持列表、详情、重命名、置顶、批量删除；历史入口在小程序 AI 页。

配置方式：复制根目录 `launcher.env.example` 为 `.env.launcher`，填写后重启系统。不要提交密钥文件。

```dotenv
AI_PROVIDER=external
AI_API_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode/v1
AI_API_PATH=/chat/completions
AI_API_KEY=填写本机密钥
AI_API_MODEL=填写文字模型名
AI_VISION_MODEL=填写具有图片理解能力且账号可用的模型名
```

## 提醒渠道及实际支持范围

| 渠道 | 当前实现及条件 |
| --- | --- |
| 页面提醒与站内消息 | 页面轮询提示；后端定时生成去重站内消息；小程序「消息中心」已接通 `/notifications` 列表/未读数、单条已读与全部已读，连续两次漏服家属预警在此呈现 |
| 日历与闹钟 | Web 端可下载未来 31 天待服药任务的 ICS（含 VALARM）；小程序提醒详情可直接「添加到手机日历」（`wx.addPhoneCalendar`，带 0 分钟提醒）。微信不允许小程序直接创建系统闹钟，二者都属于引导辅助，实际响铃由日历/系统决定 |
| 状态栏/锁屏通知 | 浏览器授权后使用 Service Worker 显示系统通知；样式由浏览器与系统决定 |
| 语音 | 页面运行时使用设备浏览器语音合成，需用户启用和设备支持；不是后台电话呼叫 |
| 手机短信 | 需配置真实短信网关、验证手机号并主动开启；记录网关接受状态，不能据此认定手机已收到 |

纯 Web 页面无法直接写入手机系统闹钟，也不保证关闭浏览器后的系统推送或语音。当前 Service Worker 用于显示通知，不包含 Web Push 服务器订阅链路。

**Quartz 调度与四类预警**：用 `RAMJobStore` 内存 JobStore（不建 `QRTZ_*` 系统表），`QuartzConfig` 注册六个 Job + Trigger——到点投递每 30 秒、漏服扫描每 5 分钟、有效期与余量扫描各每 6 小时、草稿清理每 6 小时、长期计划滚动补生成每天 00:30；`AutowiringSpringBeanJobFactory` 让 Job 能注入 Spring Bean。`ReminderAlertService` 扫描最近 25 小时内超过宽限期仍未确认的 PENDING 任务，向本人、主要联系人与**授权家属**写 `SYSTEM` 站内消息，并用 `reminder_alerts(user_id, alert_type, dedupe_key)` 唯一键去重保证「同一件事只提醒一次」；`expiry_date` 在 30 天内且仍有存量的计划生成有效期预警；**剩余药量**按「单次剂量 × 每日次数 ÷ 间隔天数」估算可用天数，不足 `REMINDER_LOW_STOCK_DAYS`（默认 3）天时提醒补药，同一计划同一天只提醒一次，暂停/停用/未登记库存的计划不猜。短信仍属「研究接入」范围：需真实网关与已验证手机号，发送前用 `CryptoService` 解密手机号。

短信配置：`SMS_GATEWAY_URL`、可选 `SMS_GATEWAY_TOKEN`、`REMINDER_DELIVERY_ENABLED`、`REMINDER_MISSED_WINDOW_MINUTES`、`REMINDER_EXPIRY_ALERT_DAYS`、`REMINDER_LOW_STOCK_DAYS`、`QUARTZ_ENABLED`。网关须支持 HTTPS（本机测试允许 localhost HTTP），以 POST 接收 JSON，并按请求号去重。未配置网关时禁止验证码发送和短信启用。漏服处理分两阶段（默认原定时间 + 30 分钟预警、+ 60 分钟自动标记 `MISSED`，含今天、标记后可补记），两个阈值可在小程序「我的→漏服提醒设置」按用户级自定义（5~1440，自动标记 > 预警）；`REMINDER_MISSED_WINDOW_MINUTES` 继续作为自动标记阈值的兜底键。

## 溯源与隔离

溯源范围是资料来源、提供人、原文原图、确认人及时间、操作留痕和问答引用依据，不涉及药品流通实物追溯。模型问答读取当前账号有权访问的业务上下文，不自动修改计划或生成处方。

草稿归属提交者；原图通过鉴权接口读取并禁用缓存；计划来源与图片按档案访问权限开放。聊天、档案授权和账号会话相互隔离。注销账号时清理私人草稿与渠道数据；存在需保留的跨账号来源关联时按既有保留规则处理。

## 开题要求逐项查缺补漏（2026-11-27 收尾）

按开题报告「研究内容」五类要求逐条核对。状态说明：**已落地**＝代码、迁移与自动化验证齐备；**部分落地／需真机验收**＝功能已实现，但依赖外部配置或真实设备才能完成验收；**边界**＝明确不做或受技术形态限制。

### 1. 用药档案

| 要求 | 落地位置 | 状态 |
| --- | --- | --- |
| 家庭成员档案 | `medication_profiles`、`MedicationProfileService`；Web `/profiles`、小程序建档与切换 | 已落地 |
| 药品资料 | `medicines` + 说明书条目；`MedicineService.list()` 加 `@Cacheable("medicineCatalog")` | 已落地 |
| **病史、过敏史** | `V28` 增 `medical_history` / `allergy_history`；`ProfileDtos`、`MedicationProfileRepository`、Web 档案详情编辑与展示 | 已落地 |
| **手动 / 扫码录入** | 表单录入一直可用；`V28` 增 `medicines.barcode` 唯一键，`GET /medicines/barcode/{code}`，小程序 `wx.scanCode` → 自动匹配药品，未收录提示手动选 | 已落地（扫码需真机相机） |
| **距有效期不足 30 天预警** | `medication_plans.expiry_date`；`ExpiryAlertJob`（6h）+ `ReminderAlertService.scanExpiring()`；`GET /statistics/expiring` 与 Web/小程序「用药统计」页 | 已落地 |

### 2. 用药提醒

| 要求 | 落地位置 | 状态 |
| --- | --- | --- |
| 药品、剂量、时间 | 计划表 `dosage_text` + `V28` 新增 `dose_amount` / `dose_unit`；排期生成 `reminder_tasks` | 已落地 |
| **Quartz 调度站内提醒并记录状态** | `spring-boot-starter-quartz` + `QuartzConfig` 三个 Job/Trigger；`ReminderDeliveryJob` 每 30 秒调用 `deliverDue()`；状态落 `reminder_tasks.status` 与不可变 `medication_records` | 已落地 |
| **短信和推送接入研究** | `SmsGateway`、`ReminderChannelService`、ICS 日历（VALARM）、Service Worker 系统通知；短信网关以环境变量配置，未配置时禁用 | 部分落地／需真实网关验收 |
| **连续两次漏服向授权家属预警** | `MissedDoseAlertJob`（5min）+ `ReminderAlertService` 连续漏服计数（`missed_dose_streaks`）：单次超时只写本人站内消息，**第二次连续漏服**才通知授权家属并写 `reminder_alerts` 去重；补记已服药会清零连续计数 | 已对齐（V35） |
| **剩余药量不足补货预警** | `medication_plans.remaining_quantity` + `dose_amount` + `schedule_rule`；`LowStockAlertJob`（6h）+ `ReminderAlertService.scanLowStock()` 按「单次剂量 × 每日次数 ÷ 间隔天数」估算可用天数，低于 `REMINDER_LOW_STOCK_DAYS`（默认 3 天）写站内消息；暂停/停用/未登记库存不猜，同一计划同一天去重 | 已落地（6 项测试） |
| **长期计划滚动补生成** | `RollingScheduleJob` 对无固定疗程的启用计划按当前时间滚动补 7 天窗口，窗口末端不足 3 天时续期，靠 `uk_plan_schedule` 与先查后写保证不重复 | 已落地 |

### 3. 智能问答

| 要求 | 落地位置 | 状态 |
| --- | --- | --- |
| 可核对来源的本地药品知识库 | `medicine_interactions` / `medicine_allergens`，每条带 `source_title` + `source_version`；药品详情与问答附来源 | 已落地（教学摘录，不替代说明书） |
| 外部开源模型 API | `ExternalApiAiProvider`（OpenAI 兼容）、`AI_PROVIDER=external`；`AI_VISION_MODEL=deepseek-flash` 图片；`/ai/transcriptions` 独立 ASR | 已落地（需自备 Key） |
| 保存历史 | `ai_conversations` / `ai_messages`；列表、详情、重命名、置顶、批量删除 | 已落地 |
| **提示药物相互作用风险及资料不足** | `InteractionService.check()` / `digestForProfile()` + `AiSafetyRules`：「资料不足不等于安全」、必须与医生/药师核对；计划录入与药品详情显示风险卡 | 已落地 |

### 4. 统计与管理

| 要求 | 落地位置 | 状态 |
| --- | --- | --- |
| 按时服药率、漏服次数 | `StatisticsService.statistics()`；口径＝已服 ÷（已服 + 漏服），跳过/待确认不进分母，延后谱系按一个剂次归并 | 已落地 |
| 药品消耗、剩余数量、耗尽时间 | `V28` 库存字段；确认 TAKEN/PARTIAL 后 `consumePlanDose()`；按「剂量 × 每日次数 ÷ 间隔天数」估算日均消耗与可用天数；**未登记库存不显示为 0** | 已落地 |
| **报告导出** | `GET /statistics/export`，UTF-8 BOM CSV + `Content-Disposition: filename*=UTF-8''...`，附口径与免责声明；小程序「用药统计」页已接通导出并保留免责声明，默认最近 30 天，新增「本月 / 上月」自然月快捷项 | 已落地（小程序端已接通） |
| 普通用户 / 家属 / 管理员权限 | `SecurityConfig` 路径级 `ROLE_ADMIN` + 服务层 `requirePermission(..., "VIEW_REMINDERS")`、`family_relations` + 细粒度 `care_authorizations`；统计接口按档案重新鉴权 | 已落地 |

### 5. 安全与测试

| 要求 | 落地位置 | 状态 |
| --- | --- | --- |
| Spring Security | 无状态 JWT、`@EnableMethodSecurity`、统一错误响应与 `accessDeniedHandler` | 已落地 |
| **敏感字段 AES-256 加密** | `CryptoService`（AES-256-GCM、`v1:` 前缀、随机 IV、历史明文兼容、软失败解密）；覆盖手机号、病史、过敏史、录入原文与剂量文本，写入加密、读取展示前解密；无 `LIKE` 检索依赖 | 已落地（生产须设 `APP_CRYPTO_KEY`） |
| 操作日志 | `audit_logs` 记录操作人、动作、对象、结果；问答每次请求写审计 | 已落地 |
| **Redis 缓存** | `spring-boot-starter-data-redis` + `@EnableCaching`；默认 `CACHE_TYPE=simple`，部署设 `CACHE_TYPE=redis` 才切换，避免本机未启动 Redis 导致查询失败 | 已落地（切换需部署验证） |
| 功能 / 权限 / 提醒 / 问答 / 异常测试 | 后端 `mvn -q -o test` **137 项全通过**（含 `SensitiveFieldEncryptionTests` 5 项、`AdminCatalogTests` 4 项、`MissedDoseAutoRecordTests` 13 项、`RollingScheduleTests` 4 项）；前端 `node --test tests/*.test.mjs` 38 项中 6 项通过、32 项跳过（Web 用户端下线后的过时测试），`vite build` 通过；小程序静态校验通过；真实 MySQL 上 V1–V36 迁移成功并跑通 19 项端到端冒烟（注册→建档→草稿→确认→暂停/恢复） | 已落地（真机与外部配置仍需人工验收） |

**草稿生命周期与计划暂停（`V29`）**：针对「录入计划能否暂存不立即应用、草稿能否删除、提醒能否中途开关」，补上完整的草稿闭环——`plan_imports` 增 `status(PENDING/CONFIRMED/DISCARDED)` 与 `discarded_at`，新增草稿列表/详情/丢弃接口与 7 天超时清理 Job；计划增 `paused_at` 与 `pause`/`resume`，暂停作废未来待服剂次、恢复时按 `schedule_rule` 重算并把暂停期间错过的剂次记为「跳过」。录入助手新增「我的草稿」恢复/删除入口，日历与计划列表的动作菜单改为「暂停/恢复/停止」。这使「档案是容器、计划是规则、提醒是实例化、记录是不可变事实」四层关系在交互上闭环，且提醒始终从计划派生、不产生孤儿任务。

**本轮修复的口径回归**：日历与统计原先按「最需要注意」优先级折叠延后谱系（PENDING > POSTPONED > MISSED > COMPLETED），会把一剂「延后后已服用」的药算成延后甚至漏服。现改为**终态优先**（COMPLETED > SKIPPED > MISSED > PENDING > POSTPONED），日历格子的「待办优先」配色仍保留原 `highest()` 语义，两者用途不同。

**仍需人工验收的边界**：真机录音/扫码、真实短信网关与手机系统推送、Redis 切换后的缓存行为、外部模型回答质量、小程序后台隐私协议与合法域名。演示数据均为虚构教学数据，不能代替真实接口验收。

## 数据库与验证

Flyway V22 统一账号角色并增加识别、邀请码和来源表；V23 增加提醒渠道与投递记录；V24 增加计划改版关联及机构类型约束；V25 增加问答图片；V26 增加家庭计划码；**V27 撤销 `DOCTOR` / `REVIEW_DOCTOR` 角色并下线医生接口（访问返回 404）**；**V28 增加病史/过敏史、药品条码、计划剂量/库存/有效期、`medicine_interactions`、`medicine_allergens`、`reminder_alerts`，并把手机号列扩宽到 `VARCHAR(255)` 以容纳 AES 密文**；**V29 给 `plan_imports` 增加 `status` / `discarded_at` / `updated_at`，给 `medication_plans` 增加 `paused_at`，支撑草稿闭环与计划暂停恢复**；**V30 给 `medication_plans` 增加 `reminder_enabled`，区分「未启用」与「已暂停」**；**V31 删除 3 张历史审核表；V32 删除剩余 6 张医生语义表、新建中立的 `plan_invitations` 承接家庭计划码，保留 `special_medicine_catalog` 作为药品目录属性（收敛后共 37 张表）**。启动时自动迁移，不要手动重复导入旧结构覆盖当前数据库。

后端自动化覆盖跨账号读取限制、邀请码目标及幂等、图片接口构造、未配置图片模型、短信验证码尝试限制、日历授权与提醒去重、计划转交与照护授权回归、AES 加解密、统计口径、CSV 导出、有效期窗口与延后谱系归并、草稿丢弃脱敏与不可复活、已确认草稿幂等、暂停/恢复的剂次与权限；H2 测试 schema（`isolation-schema.sql`）与生产 Flyway 迁移保持同步。前端生产构建与会话/数据隔离检查另行执行。外部模型识别质量、真实短信与不同手机的系统提醒仍需配置真实环境后验收。

## 2026-11-29 复核

按题目审核表与开题报告重新逐条核对，技术栈与五条业务主线一致。原列出的管理员后台职责、小程序报告导出、连续两次漏服口径已全部对齐：V34 补齐药品资料（含规格/批号/适用人群）、分类版本、相互作用、公告管理与问答审核五项管理职责；V35 补齐连续两次漏服家属预警与小程序消息中心；报告导出已在小程序端接通，并新增「本月 / 上月」自然月快捷项。完整清单、证据与各阶段整改记录见 [开题对照检查报告](开题对照检查报告-2026-11-29.md)。仍需外部配置或真机验收的依赖见上文「仍需人工验收的边界」，不属于代码缺口。

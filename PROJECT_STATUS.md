# 家庭用药助手｜项目现状审查

## 多档案、多计划与全家提醒 · 2026-12-30 17:21 +08:00

本轮基于现有工作区，保留下文分龄注册、监护同意和原照护授权流程。没有发布、重启运行服务或修改真实家庭数据。

- 档案列表按 isOwner 区分本人和家庭照护，接收的 DEPENDENT 仍归本人。按 ID 去重、按姓名搜索，同名用档案号区分。成员切换仅影响当前页。计划按成员刷新状态统计、库存与有效期，变更录入对象需确认放弃未保存内容，已保存草稿留在原档案。
- 单人提醒保留添加、服药记录、日历、提醒方式、调整计划、过往计划六个入口。修正授权不足时宫格缺项，受限入口点击说明原因。全家提醒默认今日，按成员分组，可筛日期、成员和状态，点成员进入单人视图。确认和补记按 canRecord 与任务状态显示，延后在详情按原时间窗执行。两种界面共用同一数据与授权。页面丢弃旧请求，账号变化后旧响应不能触发新账号退出。
- 新增只读 GET /api/v1/reminders/family，参数 profileId、from、through 均可选，日期为 YYYY-MM-DD，默认从今日起，through 含当天。校验查看授权后按档案批量查任务，按任务 ID 去重，延后仅关联同档案同计划的任务。汇总不排期、不发送。旧服务返回 404 时逐档调用既有查询，仍按授权检查。
- GET /api/v1/medication-profiles 和档案保存响应增加 canViewReminders、canAddPlan。GET /api/v1/reminders/plan-history 新增 statusCounts，按同一档案、关键字和状态条件统计所有页，详情返回 profileName。既有任务、服药记录及库存写接口契约不变，任务加锁后复核计划、档案及确认权限。
- 数据库无新增迁移或结构变更。沿用 users、family_relations、care_authorizations、care_permission_grants、medication_profiles、medication_plans、reminder_tasks、medication_records、plan_stock_boxes。档案归属与有效授权决定可见范围，任务按 plan_id 关联计划，记录按 reminder_task_id 关联任务，库存按计划扣减或恢复。其他工作区迁移不计入本轮。

### 本轮文件清单

|目录|文件|
|---|---|
|backend/src/main/java/com/example/medremind/|controller/ReminderController.java、dto/ProfileDtos.java、repository/ReminderRepository.java、repository/PlanHistoryRepository.java、service/MedicationProfileService.java、service/ReminderService.java|
|backend/src/test/java/com/example/medremind/|CarePermissionAndAccountClosureTests.java、CareRequestPlanShareTests.java（测试查询参数兼容）|
|miniprogram/utils/|api.js、profile-role.js、request.js、reminder-doses.js、care-page-reading.js|
|miniprogram/pages/|profiles、profile-detail、plan-list、plan-history、reminders 各自的同名 .js 和 .wxml，另有 reminders/reminders.wxss、plans/plans.wxml、ai/ai.js、profile/profile.js、reminder-detail/reminder-detail.js|
|miniprogram/components/|plan-assistant/plan-assistant.js|
|scripts/|test-care-reminders.cjs、test-care-reminder-fixes.cjs、test-plan-assistant-form.cjs、test-plan-list-entry.cjs、test-session-restore.cjs|
|根目录|PROJECT_STATUS.md|

### 本轮验证

|范围|结果|
|---|---|
|Spring Boot、MockMvc、H2 MySQL 模式，最终专项 11 类|166 项中 165 通过，0 失败、0 错误，1 项 MP3 隔离用例因未设置 TEST_MP3 跳过。包括 CarePermissionAndAccountClosureTests、CareRequestPlanShareTests、LowStockAlertTests、MiniprogramAuthTests、ProfileCreateTests、ProfileUpdateTests、ReminderDetailTests、ReminderDispatchTests、ReminderCalendarStatusTests、ReminderConfirmWindowTests、UserDataIsolationTests。|
|五人家庭与独立回归|合成五档案、五计划同药同剂量同时到期。校验单人和汇总的任务 ID、筛选、只读授权、重复确认、撤销、漏服补记、库存隔离、错误档案暂停拒绝、单人暂停与计数、撤权后不可访问。另有同名档案、原档交接、修改、替换、撤回及消息派发用例。未把独立用例计为一次真实家庭端到端操作。|
|小程序|node --test scripts/test-*.cjs 共 220 项全部通过，包含六入口、同名搜索、跨账号响应、选档、表单防串档与全家统计。node .tmp/check-miniprogram.js 通过。微信 wcc 编译 34 个 WXML、wcsc 编译 35 个 WXSS，退出码均为 0。|
|失败和重试|中途测试启动受限、旧用例预期与换人清空冲突、工作区其他测试字段不同步等均已重跑。单独离线复测建档与本地回环模拟计划提取共 15 项通过，不与最终专项累加。最终专项无失败。|
|未验证|未做真机、实际微信或短信送达、大规模档案压测、独立 MySQL 联调及最新工作区全套后端复测。截图中 GET /api/v1/me/age 的 404 未在原运行实例复现。当前源码 AgeRegistrationController 已注册该路径，不能据此判断运行实例已更新。|

## 分龄注册与监护同意 · 2026-12-30 17:10 +08:00

基线 `ab9a79e` 加当前工作区。下文早期快照中的自动开户、照护人资格、页面数量和测试次数以本节为准。当前小程序注册 27 个页面。保留原有 USER 角色、短信随机码、密码和重设流程。未恢复普通微信登录入口，未提交或部署。

### 分龄依据和操作入口

年龄取账号本人的生日，按服务端当天动态计算周岁，不取所选档案年龄。既有账号可以继续登录，年龄未知时引导在「我的 → 设置 → 年龄与监护」补录。保留原有记录及提醒，限制结构性写入，保留日常服药操作。已核验生日不能直接修改，错误需人工复核。

|本人年龄|结果与后续操作|
|---|---|
|未满 8 岁|拒绝独立开户。监护人用原有无账号家属代管流程建档、维护计划。|
|8–13 岁|本人提交监护人手机号。成年监护人用自己的账号在消息中心或设置独立查看申请，核对脱敏号码和年龄，分别确认监护关系、信息处理说明后再确认。未注册监护人可先自行注册。拒绝、过期或撤回后可以重新申请。|
|14–17 岁|通过年龄核验后自主开户，建议家属协助核对重要用药安排。没有自动授权，AI 仍受原有只读边界限制。|
|18 岁及以上|成年人可在不同档案分别担任照护人和被照护人。达到 `SENIOR_GUIDANCE_AGE`（默认 80）且未受照护时，首页提示邀请家人并推荐关怀模式。可选暂不需要，后端记住已处理阶段，不限制自主管理。|

验码后已注册号码返回原账号会话。新号码仅取得 10 分钟注册凭证，重新验码轮换凭证，成功开户在同一事务内消费。监护申请有效 48 小时，同一对象只保留一个有效申请，24 小时最多申请 6 次。监护人同意时仍未开户，申请人查询并重新核验有效凭证或重新验码后才可开户。删除通知不影响真实申请。

**答辩演示**　用合成资料走一次 8 岁申请，切到监护人账号，在删除通知后由独立入口同意。申请人再次验码完成注册。监护人在家庭照护中发送对应档案，被照护人另行确认，核对双方的 `profile_id` 一致，再演示撤回同意。信息处理同意和档案授权分开记录，撤回后限制需同意的后续处理并保留历史，人工复核可从年龄与监护页联系管理员。

### 接口、迁移与修改范围

- `POST /api/v1/auth/login/phone`、旧 `POST /api/v1/auth/register/phone` 统一使用注册凭证，旧微信绑号仅允许关联已有会员。新增 `POST /api/v1/auth/registration/complete`、`GET/POST /api/v1/me/age`、`POST /api/v1/me/age/acknowledge`、`GET /api/v1/me/guardian-consents` 和 `POST /api/v1/me/guardian-consents/{id}`。详见 [接口契约](docs/api-contract.md)。
- `database/migrations/V62__age_registration_and_guardian_consent.sql` 增加 users.account_birth、birth_basis、age_prompt 及 registration_sessions、guardian_consents。生日加密，凭证存摘要，保留监护人、申请对象、范围、处理时间及状态，不批改旧用户资料。部署前先备份并按顺序执行 Flyway。
- 后端在 `backend/src/main/java/com/example/medremind/` 下新增 controller/AgeRegistrationController、security/AgeGuard、service/AgeRegistrationService、service/RegistrationTrust。调整 AuthController、AuthDtos、User、AuthService、PhoneAccountService、RealNameService、FamilyService、MedicationProfileService、AccountDeletionService 和 application.yml。
- 小程序新增 `components/age-registration/index.*`、`pages/age-protection/age-protection.*`，修改 app.json、utils/api.js 和登录、首页、家庭、消息、设置页。回归修正 ai/ai.wxss 和 ai-float-ball/index.wxss 中内嵌图标颜色与现有主题不一致的问题。
- 测试覆盖 MiniprogramAuthTests、CareRequestPlanShareTests、ProfileCreateTests、AuthServiceTest、MemberFixture 及相关档案、计划、提醒、权限与隔离测试的合成成人数据。同步 isolation-schema.sql 和 AdminCatalogTests、AdminLeafletTests 中工作区 V61、V63 对应的测试字段。小程序脚本 test-age-protection.cjs、test-login-navigation.cjs、test-announcements-month.cjs。同步两份 README、接口契约和手机号登录说明。

### 实测边界

|环境与检查|预期和实际结果|状态|
|---|---|---|
|Windows，Java 17，MockMvc、H2，Maven 离线，启用本机离线音频测试|45 类 354 项，354 通过，0 失败、错误、跳过。含 7 岁拒绝与无账号代管、8/13/14/17/18/79/80 岁、旧账号、生日变化、凭证轮换和重放、同意/重复/拒绝/过期/重申/撤回、删除通知和档案隔离。缺少正式核验适配器时拒绝开户也有测试。|通过|
|独立 MySQL 合成数据|V55 经 V56 升至 V62，校验成功，重复执行无新增迁移，测试记录保留。工作区后来出现的 V63 不在此轮 MySQL 验证范围。|通过至 V62|
|Node 小程序脚本和静态检查|`node .tmp/check-miniprogram.js` 通过，`node --test scripts/test-*.cjs` 共 216 项全部通过。包含未完成注册不写会话、重复点击、取消、重试、高龄提示和关怀模式。|通过|
|微信开发者工具本机编译器|wcc 编译 34 个 WXML，wcsc 编译 35 个 WXSS，退出码均为 0。|编译通过|
|开发者工具完整交互、Android/iOS、微信分享与客服、真实短信、实名及监护资格服务|本轮无真机或真实送达证据。|未验证|

**正式环境仍需接入**　演示仅使用虚构出生日期和模拟核验。手机号只证明号码控制权，勾选声明也不能独立证明法定监护资格。正式开户需要可信本人身份与号码绑定核验、真实实名服务和必要的监护证明核验。`RegistrationTrust` 当前仅提供适配接口，缺失时阻止正式开户。上线前还需核实数据留存和人工复核流程，不能把本轮测试作为正式合规结论。

## 毕业设计验收更新 · 2026-12-30（前次快照）

审查时间 **2026-12-30T10:15:29+08:00**（Windows 主机）。版本为 `ab9a79e` 加本次审查的工作区，含此前未提交的 V57、消息、公告和首页等改动。未提交、推送、发布。本节为当前结论，后附 **2026-12-29 历史快照**，保留其项目地图和设计背景。两者冲突时以本节及现行源码为准，旧风险表不能作为本轮失败清单。

**结论**　核心路径已具备使用合成数据做本地答辩演示的条件。Spring Boot 隔离回归、独立 MySQL 迁移、Redis 目录读写、离线语音、前端构建及小程序静态编译均有实测。尚不能签署真机和外部送达验收。没有对真实用户做建档、发送、服药、注销或密钥轮换。

### 一、逐项对照

对照开题报告的研究目标、3.1–3.5 和技术方案，以及题目审核表的功能与测试要求。已实现表示源码存在实际执行链路。部分实现表示仍有范围限制。未验证表示未取得指定环境的运行证据。本文列出的测试范围以本轮报告为准。

|开题要求 / 审核表对应项|状态|实现、验证依据及限制|
|---|---|---|
|3.1 需求与架构 / 开发环境|已实现|原生小程序 26 个页面、Vue 3 管理台、Java 17 / Spring Boot、MySQL、Quartz、Security。应用通过 REST 访问同一组账号、档案和任务，未添加第二套照护系统。|
|3.2 档案 / ①家庭成员、健康资料|已实现|`MedicationProfileService`、`FamilyService`、`pages/profiles`。本人自建为本人型，照护人维护为照护型，本人接收为被照护型。以账号、有效关系及 `profile_id` 定位。交接保留同一 ID，同名不同 ID 不合并。历史遗留同名档案未批改。|
|3.2 档案 / ①手工、扫码、药品字段|已实现|`ProfileMedicineService`、`MedicineService`、`pages/profile-medicine-edit`。目录扫码辅助核对，名称、规格、批号、有效期与可选的适用人群和用法摘录分开保存。后两项来自用户核实的原资料，旧行留空，不生成剂量。扫码真机未验证。|
|3.2 / ①有效期及库存|已实现|`PlanInventoryService`、`ReminderAlertService`。同药不同计划隔离，分盒维护数量和到期日，按先到期先用预测，不直接扣减。沿用既有临期边界 ≤30 天，含第 30 天，比审核表“不足 30 天”的字面界限多一天，试验按含边界执行。已过期独立提示。|
|3.3 / ②计划与接收|已实现|`PlanImportService`、`ReminderService`、`CareRequestPlanShareTests`。支持仅档案、附带及补发计划、确认后开启、只接收不开启、修订、暂停恢复、停止、撤回及替换。代管档案保存与向家人发送分开。已接收版本变更待确认，历史事实保留。|
|3.3 / ②任务、记录、漏服补提醒与家属预警|已实现|`ReminderPreferenceService`、`ReminderAlertService`、`ReminderService`。保留原时钟、连续两次才通知的限制、补记重算、重复确认保护及分盒扣减。自动化直接驱动业务服务，生产调度长时间运行未验证。|
|3.3 / ②短信及微信通知|部分实现|有渠道授权、投递台账、失败处理和测试替身。网关受理、手机收到、用户服药分别取证。真实外部送达未验证。|
|3.4 / ③本地知识、问答记录与安全|已实现|`AiAuthorizedContextRepository`、`AiConversationService`。公开说明书按问题和已发布版本检索，引用与上下文对照。权限失效则拒绝，页面说明和档案问答分开。说明书匹配为药名、通用名或标题匹配，仍可能漏掉简称、别名或图片中未输入的名称。|
|3.4 / ③模型、图像、语音与异常|部分实现|有拒答、来源展示、图片和转写授权、人工核对草稿、模型不可用测试。本地普通话语音与 MP3 下载验证通过。外部模型质量、真实图片识别率及转写准确率未验证。|
|3.5 / ④按月统计、消耗、耗尽与报告|已实现|`StatisticsService` 与 `pages/statistics` 共用时间范围，按时、完成、漏服分列，CSV 与页面取同一结果。预测限于已生成的未来时点，不能推断完整远期疗程。|
|3.5 / ④普通用户、家属和管理员|已实现|家属仍是普通用户，按当前关系分别担任照护人或被照护人。管理端 `/admin/**` 独立控制台，包含账号、分类、药品、说明书、相互作用、公告、问答审核、告警和审计。角色及写入测试见下表。|
|3.5 / ⑤权限、加密、日志与缓存|已实现|BCrypt、JWT 会话校验、AES-256-GCM 敏感字段、审计及公共目录缓存。真实旧库密钥兼容、正式密钥托管及多实例缓存故障切换未验证。|
|⑤功能、权限与异常测试|部分实现|本地自动化结果见第三节，真机和实网有待验收。未使用真实个人资料进行传输。|
|边界与排除项|暂不适用 / 未实现|独立家属账号、恢复普通微信登录、AI 自动处方和代替用户确认均暂不适用。跨设备同步公告阅读状态、通过运营商送达回执核实终端签收未实现，不能写入论文实测结论。|

### 二、关键业务规则与本次修复

1. **身份与授权。** `family_relations` 定位具体档案和照护人，`care_authorizations` 与 V56 的 `care_permission_grants` 判断是否当前有效。家庭照护页仅在照护人账号展示“允许被照护人自行修改”的 8 项开关，被照护人账号不展示功能授权开关，只保留只读权限摘要与撤销关系。后端仍保留档案本人向照护人逐项授予 `EDIT_PROFILE_INFO`、`MANAGE_PROFILE_MEDICINES`、`EDIT_PLAN_MEDICINE`、`EDIT_PLAN_SCHEDULE`、`MANAGE_REMINDER_SETTINGS` 等权限的接口；反方向由照护人设置被照护人可自行修改的例外。多照护人要对同一项目全体同意，撤销一项立即失效。日常确认、补记和延后按原执行权限办理。提醒、服药记录、药品资料和统计权限独立校验。
2. **登录与注销。** 演示环境沿用随机验证码、限流及一次验证，未恢复普通微信登录。设置中的退出登录撤销当前 JWT 摘要，不影响另一会话。网络异常可明确选择仅本机退出。改密继续递增会话版本。账号注销先预检，有有效关系时双方均需先进入家庭照护处理，解除后再预检、验密并二次确认。事务内仍会检查共享数据，不能通过前端绕过。未在真实账号执行。
3. **保存到档案与换人。** 此前本机运行进程早于冲突接口编译，出现过预检 404。本机原服务重启后健康检查正常，测试后端确认有权限可调用、越权时不可访问。无法单凭截图证明当时请求的具体服务实例。现在缺失或异常的预检结果阻止提交，保留填写供重试。家人代录可点用药人旁的“更换”，仅可选有权限的档案。已存草稿切换先确认并保留原档案草稿，不能把原附件自动带给其他人。替换旧计划锁定原档案。
4. **计划与任务。** 预检区分硬冲突和警告，仅有新增权限时隐藏已有药品、时段等明细。正式写入锁档案并重新检查有效计划，恢复、启用也执行；同起始时刻的单次同药计划阻断。现有不同周期恰好首尾相接仍保留间隔警告，需人工核实，不能当作系统保证所有相邻计划都无重复。未确认、已拒绝或未启用的接收计划不为接收人排期待服任务。暂停期不回填，停止提醒、停止计划、撤回计划各用原有状态操作。
5. **补提醒与连续漏服。** 最多两次稍后提醒，间隔乘次数不超过预警时间，同刻预警优先。手动延后的原剂次不改计时起点。修改规则后扫描符合条件的未决任务读取当前设置，迁移排除的旧剂次不追标。已发预警从实际预警时刻再等 30 分钟，未开启预警时按原定时点加预警间隔再加 30 分钟。补记、跳过和撤销后按同档案同计划的有效剂次重算连续漏服，保留其后仍存在的漏服。连续两次才通知具备有效查看提醒权限且开启接收的照护人。此前已送出的通知无法撤回。
6. **投递。** 站内用唯一台账去重。短信使用同一台账 ID 请求网关，失败或发送中超过 2 分钟可再次认领，最多 3 次，`ACCEPTED` 仅表示受理。微信按授权额度和任务状态复核，发送中超过 5 分钟结果未知按失败处理，不盲目消耗下一次授权。外部平台本身是否按请求 ID 去重未验证。
7. **统计定义。** 当前选择自然月或自定义区间，延后链按根任务原定日期归月，排除取消，计划次数含待确认、不含跳过。完成次数含部分服用，另列部分次数。按时要求完整服用且有效 `actual_at` 落在原时点前后 30 分钟内，包含两端，偏早、偏晚、部分和未知时间均不计入按时。按时率、完成率、漏服率分母均为完成次数加已标漏服次数，分母为零不显示百分数。30 分钟是本轮提出的统计窗口，不是用药指导，不改变提醒和业务确认时限。补记沿用系统登记时间，没有可靠的真实服用时间时无法推断实际依从性，不应在论文中当作传感器观测结果。
8. **消耗和预测。** 优先取未撤销的实际数量及单位，全量确认未另填时沿用确认的单次剂量；缺量可取同档案分盒实际分配。无法确定或单位不兼容则标注不合计。确认和更正走原库存事务，撤销按原分配回补。剩余可用量是当前快照，日均可用天数为估计。首次不足按未决任务与届时仍有效的盒子推算，总量用完日期独立展示。无数据不填零、不跨单位猜算，预测不扣库存。
9. **AI 与隐私。** 用药知识问题优先检索具体药名、通用名、标题，再截取最多 8 条各药最新有效说明书。引用须能在最终上下文核对。没有相互作用匹配不能据此声称安全。纯页面说明不取表单，资料问答按档案和记录权限取数。普通知识提问减少附带计划，历史资料原文仅限本人管理范围及相关提问。例外日志不记录供应商错误正文。录音转写、问答图片上传前再次确认，取消或账号变化放弃，计划提取沿用资料发送许可和人工确认。没有实际向外部模型传输个人资料。
10. **安全与缓存。** 生产环境拒绝模拟通道、默认演示库及缺失、过短或共用的加密和签名密钥。密钥分别由部署环境提供，勿将本地启动配置入库。不要直接覆盖旧钥，须在副本中试解密并完成重加密和回滚演练。缓存仅用于公共目录，药品、分类或说明书写入清理缓存。目录发生数据访问异常时当前进程绕过缓存查库；恢复后先确认过期或清理该应用目录键再重启实例。权限及档案不从 Redis 获取。

### 三、验收执行记录

Windows，Node 22.23.2、Maven 3.9.9，测试仅使用合成资料。下表后端分组是全量套件中的示例，不另外累加。核对 `backend/target/surefire-reports/TEST-*.xml` 时只计算本轮命令开始后生成的文件，排除 12 月 28 日遗留的 CareFlowProbeTests 结果。

|环境与证据|预期|实际|结论|
|---|---|---|---|
|MySQL 8.4.9 隔离实例，Flyway 空库|目标库初始化，无缺失演示外键，二次运行无动作|初跑暴露 V1 固定 USE 和 V28 引用不存在的药品。修正后 V1 至 V60 共 60 项，validate 成功，再执行 0 项|修复后通过|
|MySQL 隔离库，V55 → V56 → V60|保留已插入的合成通知，新授权表和消息索引可查|通知 deleted_at 为空，表与索引检查通过，重复执行 0 项|通过|
|原校验值兼容，历史 V56 → V60|使用原版 V1 和 V28，保留历史校验值升级|模拟旧库时先补齐旧脚本需要的三条合成目录记录，再由应用兼容配置迁移至 60，校验通过|通过，非实际用户库|
|Redis 8.12.2 本机临时实例，H2 合成目录|查询重复命中，发布说明书、下架药品后查到最新结果|PONG，真实 RedisCacheManager，最后一次 AdminLeafletTests 7 项通过，实例计数命中 2、未命中 9。故障分支另用异常注入验证|通过，非性能基准|
|后端 `mvn -q -o test`，H2 MySQL 模式|功能、回滚、越权和并发断言无失败|普通回归曾跳过 2 项语音测试。最后一次设置 `TEST_MP3=true`、本机 Windows SAPI 和 FFmpeg，45 类 343 项，343 通过，0 失败、0 错误、0 跳过|通过|
|MiniprogramAuthTests、PasswordSessionTests、CarePermissionAndAccountClosureTests|注册登录隔离、会话退出、注销保护、双向授权和例外|同账号另一会话仍有效。两位照护人仅一人同意时拒绝，全体同意后允许，撤回一项后再次拒绝。共享档案与历史保留|通过|
|CareRequestPlanShareTests、PlanWorkflowTests、PlanDraftAndPauseTests、PlanConflictCheckTests|交接和补发、接收、修订确认、暂停恢复、停止撤回、替换回滚及冲突|恢复和启用遇同药重叠返回冲突且不增加任务，同一时刻两条单次同药阻断。预检可用与越权均覆盖|通过|
|MissedDoseAutoRecordTests、ReminderDispatchTests、CrossWeekReplayTests、RollingScheduleTests|原定时间、漏服前补记、重复扫描、跨周、渠道失败及授权|连续漏服仅通知授权且开启接收者，补记较早一次保留后来一次。发送失败未被记作已服|通过，渠道为替身|
|LowStockAlertTests、StatisticsServiceTest、UserDataIsolationTests|并发确认、库存还原、跨月、CSV 与越权|双线程同时确认一次只写 1 条有效记录，5 单位降到 4。更正和重复撤销、同名不同计划、到期边界、时间拆分、混合单位与越权保护覆盖|通过，未作真实 MySQL 并发压测|
|AdminLeafletTests、AiConversationServiceTest、PlanExtractionClientTests、AiImageInputTests、AiStreamReaderTest|相关说明书排序、拒答、图像和提取失败、离线音频|超过候选上限仍找到目标来源，模拟模型异常有明确结果。离线 MP3 能解码、跨账号不可取且只允许下载一次|通过，外部 AI 未验证|
|AdminAnnouncementTests、NotificationManageTests、AdminAuthorizationTests、AdminDeliveryTests、AdminAiReviewTests|公告未到时不可见、到时可见、下架隐藏；通知删除不改变待办；后台权限|时间边界和无效时间拒绝、个人消息隔离、管理权限及审计测试通过|通过|
|`node .tmp/check-miniprogram.js`、`node --test scripts/test-*.cjs`|静态检查、交互回归、模拟失败重试|STATIC CHECK OK，221 / 221 通过，0 失败和跳过。含用药人、草稿、照护角色开关、注销、通知角标、录音与图片取消、关怀模式和悬浮窗|通过，Node 模拟运行环境|
|微信开发者工具目录的 `wcc.exe` 与 `wcsc.exe`|模板和样式可编译|32 个 WXML、33 个 WXSS，两个进程均返回 0|通过，仅编译器检查|
|Vue 管理端 `node --test tests/*.test.mjs`、`npx vite build`|保留原测试与构建|41 项中 9 通过、32 旧 Web 用户端测试跳过、0 失败。Vite 构建成功|通过，有跳过|
|微信开发者工具完整交互、预览二维码、Android / iOS、电量及后台调度、生产网络和外部服务|设备端和平台端共同核对|无本轮设备、外部许可或平台回执证据|未验证|

本地排查日志在忽略目录 `.tmp/grad-{60-clean,60-upgrade,60-legacy,final,ui,vite}.log`，不得把含环境路径的原始日志当作论文附件直接公开。临时 Redis、MySQL 验证实例均已关闭。测试不改变长期缓存配置，默认仍为 simple。独立数据库数据目录保留在测试机上，未清理或覆盖已有目录。

**工作区增量复验。** 首轮回归完成后又检测到工作区正在修改提醒范围和书信公告。中途检查出现公告构造参数不匹配、提醒今日计数缺失、公告详情旧断言不包含称呼及署名。保留并适配工作区新接口，修复提醒范围上界，新增时间范围和新旧公告兼容测试。上表结果以 10:09:58 启动的后端回归、V60 的三条独立迁移路径和随后的小程序及 Vue 复跑为准。未将其他工作区新增功能算作本次独立开发成果。此次命令未跑浏览器操作和管理员重新发布的完整端到端流程。

### 四、变更与部署

**接口**　沿用 `/api/v1` 前缀和既有路由，主要为补齐客户端调用、扩展参数与加固服务端校验，未新建平行入口。

|操作|调用与变化|
|---|---|
|家庭与账号|`PUT /family/relations/{id}/plan-permissions/{code}`、`PUT /family/relations/{id}/self-edit-permissions/{code}` 均带 enabled。`GET /me/account-closure`、`POST /me/close-account`、`POST /auth/logout` 分别用于预检、注销、注销当前会话。|
|药品与计划|`/medication-profiles/{profileId}/medicines` 及其单条接口增加 intendedPopulation 和 usageNote。`POST /reminders/plan-conflicts/check` 与计划 resume、enable 共用有效计划约束。|
|提醒|`GET /reminders` 新增可选 from 下界。小程序单独计算今日及当前区间计数，今日、近七天、本月至今排除未来剂次，全部保留未来安排。|
|统计|`GET /statistics`、`/statistics/export`、`/statistics/expiring`。新增按时、偏早、偏晚、部分、未知、窗口分钟、漏服率、消耗单位及缺失标识、预计首次不足及耗尽日。保留 adherenceRate 为完成率。|
|公告|`POST /admin/announcements` 可选未来的 publishedAt，留空即时发布。`GET /announcements` 根据数据库时间过滤，下架或未生效不展示。应统一 JVM、数据库与发布操作的时区。工作区还增加 `GET /admin/announcements/{id}` 与 `PUT /admin/announcements/{id}`，V60 新增可空称呼和署名。|

**本轮文件清单**　按目录归并，花括号内为各文件名。Java 主包为 `backend/src/main/java/com/example/medremind`，测试同包位于 `backend/src/test/java`。部分文件原已有本地改动，清单只描述此次涉及的功能。

|目录|文件|
|---|---|
|数据库与配置|`database/README.md`、`database/migrations/V1__initialize_medication_reminder_schema.sql`、`V28__close_proposal_gaps.sql`、`V58__revoked_login_sessions.sql`、`V59__profile_medicine_label_notes.sql`。`backend/src/main/resources/db/legacy/` 内同名 V1、V28 原件。`config/{LegacyMigrationConfiguration,CatalogCacheConfiguration}.java`、`backend/src/test/resources/isolation-schema.sql`|
|鉴权、控制器、传输对象|`security/{JwtService,JwtAuthenticationFilter}.java`、`domain/RevokedLoginSession.java`、`controller/{AuthController,ProfileMedicineController}.java`、`dto/{AdminDtos,ProfileMedicineDtos,ReminderDtos}.java`|
|仓储、服务和 AI|`repository/{AdminRepository,ProfileMedicineRepository,ReminderRepository,RevokedSessionRepository}.java`、`service/{AdminService,DemoModeGuard,MedicationProfileService,PlanConflictService,PlanInventoryService,ProfileMedicineService,ReminderAlertService,ReminderService,StatisticsService}.java`、`ai/{AiAuthorizedContextRepository,AiConversationService,ExternalApiAiProvider,OllamaAiProvider}.java`|
|后端测试|`{AdminAnnouncementTests,AdminLeafletTests,CarePermissionAndAccountClosureTests,LowStockAlertTests,MissedDoseAutoRecordTests,PlanConflictCheckTests,PlanWorkflowTests,UserDataIsolationTests}.java`、`ai/AiConversationServiceTest.java`、`service/{DemoModeGuardTest,StatisticsServiceTest}.java`|
|小程序|`miniprogram/utils/{api,format,media-approval}.js`、`components/ai-composer/{index,voice}.js`、`components/plan-assistant/plan-assistant.{js,wxml}`、`pages/` 下 family、profile-medicine-edit、reminder-settings、statistics 各自同名 JS 及 WXML，`pages/profiles/profiles.wxml`、`pages/reminders/reminders.js`|
|小程序测试|`scripts/test-{ai-composer-ui,ai-float,ai-profiles,announcements-month,care-reminders,family-care-roles,graduation,plan-assistant-form}.cjs`|
|后台与文档|`frontend/src/views/admin/AdminAnnouncementListView.vue`、`frontend/src/mock/dataset.js`、`docs/api-contract.md`、`PROJECT_STATUS.md`|

工作区同期变更包括 `ReminderController`、`AdminController`、`AnnouncementController`、`V60__announcement_letter_fields.sql`、`AdminAnnouncementDetailView.vue`、后台路由和 API、提醒页面样式和公告详情。部署时必须一起带上已有 V57、公告页、消息资源和其他仍在工作区的必要文件。V58 只存撤销摘要和 UTC 到期时间，V59 两列可空。新库在连接目标建表，历史 V1、V28 仅对匹配的旧校验值选用原件。不要自行修复校验表。先做备份和隔离恢复演练，再打包新后端与全部迁移，参照 `database/README.md`。本次未给日常使用库部署 V58 至 V60，亦未上传小程序。此前本机进程的健康状态不能代表当前所有代码已上线。

### 五、毕业答辩演示与后续实测

1. 在专用测试环境创建两个普通账号和一个管理员，用虚构档案演示本人、代管、接收后两种视角。屏幕核对档案 ID，同名档案仍应独立。
2. 先仅发档案，再补发仅接收的计划。另用新合成档案演示随档案发送、确认开启和未来生效。保留任务数、日期和计划 ID 证据。
3. 在家庭照护中核对两种角色：被照护人账号不出现功能授权开关；照护人账号逐项设置和撤回被照护人自修改例外，验证只读与获准修改路径不同。演示注销预检阻断，在确认框取消，不在演示中删除真实数据。
4. 对同档案两条同名药的不同周期计划补货，核对旧盒日期。模拟重复确认、更正及撤销。展示未决、漏服、连续两次通知及补记后的剩余计数。只在隔离环境驱动测试时钟。
5. 切换自然月和档案，核对详情、统计与 CSV；说明按时窗口、实际量、未知量、预测日期和库存事实之间的区别。
6. 用已核实的本地说明书展示来源，演示权限撤销和无依据拒答。展示公告定时发布、下架，删除一条通知再转到业务入口核对待办。演示普通模式与关怀模式、悬浮助手和本地语音。
7. 答辩前补做打包产物连接隔离 MySQL 的全链路和并发运行、重启后 Redis 失效、微信开发者工具完整运行、真机扫码/键盘/语音/预览与导出。只有获准后才验证真实短信、微信订阅、模型与识别服务。论文应将源码完成、自动化通过、设备和运营商实测分列。

---

# 2026-12-29 历史快照（以下为原审查资料）

> 原章号、统计口径、风险和行号对应旧工作区，供追溯。当前进度、版本、迁移、测试和答辩范围请引用上方更新。

生成时间 **2026-12-29 11:20:00+08:00**（项目所在 Windows 主机时间）。审查基线为 Git `ab9a79e` 加生成时的工作区，包括未提交和未跟踪的源码。本文不记录本机用户名、服务地址、任何凭据、用户样本或实际用药数据。

> **增量审查说明 · 2026-12-29**　在前一版 `2026-12-28` 报告基础上，核对了 `09f0d93`、`41f77e8`、`9fc4657`、`601c82c`、`5d8574e`、`98c1006`、`f4a08f7`、`ab9a79e` 八个本地提交，以及审查时工作区的 29 个已跟踪修改和 4 个未跟踪路径。新增内容主要包括：照护权限细化与账号注销保护、计划操作与用药冲突预检、消息中心管理/删除与公告中心拆分、AI 助手按提醒入口显隐的返回键、提醒功能宫格调整、无账号代管与家人授权档案区分、首页卡片间距修复，以及关怀模式提示音改 MP3 和整页朗读适配。第 7 节记录关怀模式在当前代码下的状态，第 9 节记录本次核验可确认的测试证据。报告不把本地提交写成已推送远端，也不把迁移文件存在写成真实数据库已执行。

## 1. 结论与评估口径

项目已具备毕业设计的主体演示链路。普通用户通过原生微信小程序建档、录入和接收计划、确认服药、查记录与统计，照护人依据关系和权限参与。管理端可维护资料、公告及审核问答。**答辩前最优先核实的是新数据库迁移能否完整执行、已实现权限与注销规则的真实库验证、统计指标口径，以及消息/公告与计划待办的边界。** 站内任务、消息入库、网关受理和用户手机实际收到是四个不同结果。

|维度|本次可证明的范围|不能据此认定|
|---|---|---|
|源码|小程序 26 个页面、4 个底部标签；后台 16 条组件路由、15 个视图文件；20 个业务控制器，179 个 HTTP 方法与路径组合；迁移文件 V1 至 V57（V56 已提交，V57 为未跟踪文件）|运行实例已加载最新代码、所有路由都已端到端可用|
|已有测试|最近同批后端 45 类 328 项，326 通过、2 跳过（2026-12-29 11:17–11:18 报告，含当时工作区后端改动）；小程序本次 25 个脚本文件 199 项通过、静态检查通过；Web 41 项中 9 通过、32 跳过；有历史构建成功记录|全部测试均执行、真实 MySQL 迁移成功、微信客户端或外部服务通过|
|运行环境|只看配置键是否存在、启动脚本、构建与历史日志摘要。未连接业务库、未执行迁移、未启动或重启服务|实际数据库版本、线上策略、真实渠道和音频可用|
|真机|**本次全部未验证**。历史截图仅说明当时界面状态|跨设备、弱网、权限拒绝、音频中断、无障碍与推送实测|

**状态定义**　「已实现」表示可追溯到代码闭环，「部分实现」表示部分路径可用或依赖外部部署，「未实现」表示未发现所述产品能力的完整入口和处理，「存在问题」表示源码可定位到行为或口径缺口。风险项明确区分静态观察与实测故障。文中测试类和脚本名是定位线索，结果按第 9 节列示；无专门证据的分支均为未验证。既有跳过项不算通过。不以代码行数、页面数或测试通过率推算毕业设计完成百分比。

## 2. 技术栈、架构与工程目录

|层|配置和实现|实际职责|
|---|---|---|
|小程序|原生 WXML、WXSS、JavaScript，`miniprogram/app.json`、`app.js`、`project.config.json`|Page / Component、微信原生录音和媒体、接口封装、跨页定位、设备缓存。无 uni-app/Taro 依赖|
|管理后台|`frontend/package.json`、`vite.config.js`、`src/main.js`|Vue 3.5、Vue Router 4、Pinia 3、Vant 4、Axios、Vite 6。开发代理转发 API，组件按需加载。用户业务由小程序承担|
|服务端|`backend/pom.xml`、`MedremindApplication.java`|Java 17、Spring Boot 3.4.5 单体应用，MVC、Validation、Security、JWT、JPA 与 JdbcTemplate 并用，Springdoc、Actuator、Quartz、Spring Cache|
|持久化|`backend/src/main/resources/application.yml`、`database/migrations/`|MySQL、Flyway，Maven 把迁移打入 classpath。测试使用 H2、隔离 schema 和 Mockito。药品目录默认 simple，可切 Redis|
|问答与语音|`ai/AiProviderConfiguration.java`、`ai/AiProperties.java`、`service/LocalReplySpeech.java`|文本提供方可选外部模型、Ollama 或不可用分支。视觉、资料提取、语音识别有各自依赖；回复语音由本机后端合成，MP3 另需转码|
|运行工具|`启动系统.cmd`、`停止系统.cmd`、`scripts/start.ps1`、`launcher.env.example`|本地环境装载、检查数据库、启动后端和后台开发服务。根目录另有手机 HTTPS 预览、端口和 AI 配置工具。不会替代微信平台的域名与隐私配置|

工作流为「小程序 / 管理端 → HTTP 或 SSE → 安全过滤器 → 控制器和服务事务 → Repository / SQL → MySQL」。后台任务由 Quartz 独立触发，提醒与预警经过站内通知、发送台账和可选外部渠道。AI 由后端装配授权上下文，计划识别结果经人工确认才进入排程。

### 2.1 源码定位约定

以下路径均相对于本文件。文中 `J/` 表示 `backend/src/main/java/com/example/medremind/`，`T/` 表示同包的 `backend/src/test/java/com/example/medremind/`，`M/` 表示 `miniprogram/`，`W/` 表示 `frontend/src/`。表内简写的服务、仓库、测试类分别在 `J/service/`、`J/repository/`、`T/` 及对应子包中，Java 文件后缀为 `.java`。正文接口默认省略 `/api/v1` 前缀，完整映射见附录 A。

|目录|用途|
|---|---|
|`miniprogram/pages/`、`components/`、`custom-tab-bar/`|业务页、共享输入与问答、计划录入、底部导航。空的 `components/ai-float/` 无实际组件入口；在用的是 `ai-float-ball`|
|`miniprogram/utils/`、`assets/`|请求、音频、授权回执、档案字段、剂次归并、库存、日期、悬浮几何与图标等本地资源|
|`frontend/src/views/admin/`、`layouts/`、`router/`、`stores/`|后台页面、响应式菜单与路由守卫、管理员会话|
|`frontend/src/api/`、`mock/`、`components/`、`composables/`、`styles/`、`utils/`|请求封装、限定演示会话的模拟数据、可复用界面和工具。遗留目录存在不代表仍有用户路由|
|`J/controller/`、`dto/`、`exception/`、`security/`|HTTP 入口、参数校验与响应、异常映射、登录与强制改密过滤|
|`J/domain/`、`repository/`、`service/`、`ai/`、`job/`、`config/`|身份实体、SQL 和数据访问、业务规则、模型客户端与上下文、定时任务及装配|
|`backend/src/main/resources/`、`backend/.mvn/`、`database/migrations/`、`database/backup/`|应用配置、构建设置、版本化表结构与历史备份位置。备份不作为当前 schema 的证明|
|`backend/src/test/`、`frontend/tests/`、`scripts/`、`docs/`|后端测试及 H2 表、Web 测试、小程序测试与辅助脚本、契约和设计说明|
|`.run/`、`.tmp/`、`backend/target/`、`backend/uploads/`、`frontend/dist/`|运行文件、检查脚本及临时日志、构建和测试产物、上传内容、Web 打包产物。未读取实际上传与备份内容|
|`work/`、`outputs/`、`.workbuddy/`、`.git/`、IDE 目录|工作材料、输出、辅助工具、版本历史与本机工程配置；未计入正式客户端路由|

## 3. 页面与导航全表

### 3.1 小程序

注册顺序取自 `miniprogram/app.json`，标题取页面 JSON。下表的路径是实际路由基名，前加 `miniprogram/`，分别接 `.js`、`.wxml`、`.wxss`、`.json` 即对应逻辑、结构、样式和配置。页面右上动态标题可能不同。★ 为原生 Tab 路由，实际导航由自定义 TabBar 渲染。

|页面|路径|入口与去向|功能和关联|
|---|---|---|---|
|登录|`pages/login/login`|启动或失效回登录 → 重设密码 / 原目标 / 首页|手机号验证码注册登录、密码登录、记住手机号、隐私指引。无普通微信登录按钮|
|重设密码|`pages/password-reset/password-reset`|密码登录的忘记密码 → 返回密码登录|先核验手机号和专用验证码，再用短时凭证重设。返回时不自动登录|
|★ 首页|`pages/home/home`|首个业务 Tab → 提醒、档案、记录、家庭、统计、消息中心、AI|问候、主要档案与家属入口、今日待服和下一次提醒；个人消息角标只统计未删除的站内消息，公告未读不再计入|
|★ 用药提醒|`pages/reminders/reminders`|底栏或接收回执 → 详情、日历、提醒方式、记录、计划管理、AI 录入|顶部档案概览右上可切换档案；六个功能入口按 3×2 等宽排列（添加/录入用药计划、查看/服药记录、日历/服药周期、提醒方式、调整计划、过往计划，已删除原「切换用药档案」宫格）；今日计数、待服药 / 已确认 / 漏服 / 全部、排序与快捷确认|
|提醒详情|`pages/reminder-detail/reminder-detail`|首页 / 提醒清单 / 消息链接传 id → 记录或消息中心|核对来源和周期，确认、补记、延后、跳过、漏服、纠错、撤销、加手机日历|
|服药记录|`pages/records/records`|首页 / 我的 / 档案或提醒详情传可选 profileId|按档案读取服药事实、时间和操作者，未指定时走后端默认档案|
|用药统计|`pages/statistics/statistics`|首页统计 / 档案有效期区域 → CSV|按月或自定义起止，计划、记录、消耗估算、临期提示|
|服药周期|`pages/calendar/calendar`|提醒快捷入口 / 计划列表 → 档案 / 指定计划|查看日历和剂次、计划状态，按权限调整时间、周期、药品、暂停或恢复|
|提醒方式|`pages/channels/channels`|提醒 → 提醒方式，带可选 profileId|订阅与次数、短信号码验证、渠道开关、投递记录和 ICS 导出|
|编辑计划|`pages/plans/plans`|计划详情传 profileId、planId → 返回列表|原计划变更表单，保存修订或送审；提交前调用用药冲突预检，硬冲突阻断，提醒类警告需确认。参数缺失回列表，原药分盒库存另在计划详情|
|我的用药计划|`pages/plan-list/plan-list`|档案查看和管理 / 录入助手 / 提醒 / 回执 → 编辑、家庭、日历、AI|按档案与状态分页；原卡展开详情，库存、生命周期、补充 / 替换、草稿入口；暂停/恢复与停止计划按服务端返回权限显隐，区分「停止提醒」与永久停止计划|
|过往计划|`pages/plan-history/plan-history`|提醒 → 过往计划|按档案筛选、搜索与详情追溯，符合条件的暂停计划可恢复|
|核对用药计划|`pages/plan-code/plan-code`|消息链接或家庭照护「待接收用药计划」传 code → 核对、拒绝或接收 → 回执|针对计划邀请，显示来源和变更，选择可用档案；与家庭申请的核对弹层分开|
|★ 智能问答|`pages/ai/ai`|底栏 / 其他页指定录入模式 → 问答或录入组件|问答档案、引用、图文和语音输入、历史会话、朗读；计划录入复用同一 Tab。使用自定义蓝色导航栏，左上角返回键仅从提醒页点击「添加/录入用药计划」进入时显示，返回或切回普通 Tab 后消失、重进默认不显示|
|计划录入助手|`pages/plan-entry/plan-entry`|其他页面悬浮窗的录入计划入口 → 本人 / 家人计划|独立宿主，复用 plan-assistant；已在 AI 页时可直接切内嵌模式。白色头部返回键已移除，仅在 AI 自定义导航栏按入口来源显示返回|
|★ 我的|`pages/profile/profile`|底栏 → 档案、记录、消息、家庭、设置、实名|账号展示与资料编辑、首次设密或改密、退出登录；个人消息角标随消息中心操作同步，部分历史微信方法无界面入口|
|消息中心|`pages/notifications/notifications`|首页 / 我的 / 业务返回 → 公告中心、家庭申请、计划核对、提醒详情|只展示未删除的个人站内消息；支持单条/全部已读、长按切换已读未读、管理模式全选与批量标未读/删除、公告入口独立带未读点、非顶部双态「顶部/刚在看」悬浮按钮。隐藏消息不删除业务待办|
|公告中心|`pages/announcements/announcements`|消息中心顶部公告入口 → 公告详情|按发布时间倒序展示当前生效公告的标题、摘要与时间；支持下拉刷新、长按切换本机已读/未读、同一 ID 防重复跳转和失败重试；本机阅读状态按账号保存，不跨设备同步|
|公告详情|`pages/announcement-detail/announcement-detail`|公告中心传 id → 原生返回公告中心|重新查询已发布列表，精确匹配 ID 显示标题、日期和全文，支持刷新、重试与下架提示；悬浮球 scene 改为 `NOTICE_DETAIL`|
|设置|`pages/reminder-settings/reminder-settings`|我的 → 设置，家庭页也可引导进入|漏服预警、稍后提醒、照护预警接收、悬浮球、自动播报及关怀模式入口|
|用药档案|`pages/profiles/profiles`|首页 / 我的 / 提醒 / 日历 → 新建、档案详情、药品、计划、统计|本人和家人档案切换、草稿恢复、健康资料、手动或扫码添加药品；明确区分无账号代管档案与家人账号授权档案|
|新建用药档案|`pages/profile-create/profile-create`|档案添加 / 草稿 draftId / 家庭流程 → 返回|本人或家属建档，健康标签、自定义信息、联系人、保存草稿和正式创建|
|档案详情|`pages/profile-detail/profile-detail`|档案列表 / 接收回执传 id → 家庭、计划、记录、录入|查看和按字段编辑，发送档案、符合条件时删除；展示账号归属/代管身份标识。edit 参数可直接打开编辑|
|药品资料|`pages/profile-medicine-edit/profile-medicine-edit`|档案药品列表传 profileId 和可选 id → 返回|新增、编辑、删除档案药品，按条码辅助查目录。独立于计划库存|
|家庭与照护|`pages/family/family`|首页 / 我的 / 消息 / 发送档案与计划 → 回执或设置|发申请、附带计划、单独补发、接收、拒绝、撤回、关系授权与撤销；「待接收用药计划」区直接读取待处理计划邀请而不依赖消息列表；被照护人账号仅显示只读权限摘要和撤销关系，不显示功能授权开关；照护人账号显示 8 项自修改例外开关，服务端禁止照护人自授权|
|实名认证|`pages/real-name/real-name`|我的 → 实名认证 → 可回首页|填写、校验、提交、状态轮询或刷新，服务支持模拟与网关模式|

**容易混淆的入口**　计划详情是 `plan-list` 页面内展开区，计划编辑才跳 `plans`。档案详情和档案列表都能看个人信息。提醒详情是一次剂次，公告详情是公共信息；公告中心独立于只含个人消息的 `notifications`。内嵌录入与独立录入只维护一套表单。非 Tab 页用 `navigateTo`，跨 Tab 定位由 `app.globalData` 携带意图后用 `switchTab`，返回时不应丢失原编辑内容。AI 页左上角返回键不是常驻按钮，仅从提醒页「添加/录入用药计划」进入时出现。

### 3.2 管理后台

以下映射来自 `frontend/src/router/index.js`，视图文件位于 `frontend/src/views/admin/`。入口由 `layouts/AdminLayout.vue` 的桌面菜单、移动端「更多」和父列表按钮承载。登录守卫检查会话与角色，后端仍独立验证。旧登录、注册、导入地址和通配路由重定向至管理登录。

|路由|视图文件|作用或入口|
|---|---|---|
|`/admin/login`|`AdminLoginView.vue`|独立管理员登录，成功进概览或原目标|
|`/admin`|`AdminHomeView.vue`|概览和常用入口|
|`/admin/alarms`|`AlarmListView.vue`|告警筛选、查看及处置|
|`/admin/users`|`AdminUserListView.vue`|账号列表、筛选，进入用户详情和测试账号创建|
|`/admin/users/new-test`|`AdminTestUserCreateView.vue`|新建测试账号|
|`/admin/users/:id`|`AdminUserDetailView.vue`|单账号信息与管理操作|
|`/admin/audit-logs`|`AdminAuditLogListView.vue`|查看审计日志|
|`/admin/deliveries`|`AdminDeliveryListView.vue`|投递台账与虚拟短信记录|
|`/admin/leaflets`|`AdminLeafletListView.vue`|按药品管理草稿、发布、编辑与下架|
|`/admin/medicines`|`AdminMedicineListView.vue`|药品清单、检索与上下架|
|`/admin/medicines/new`|`AdminMedicineFormView.vue`|从清单新增药品|
|`/admin/medicines/:id/edit`|`AdminMedicineFormView.vue`|从清单按 ID 编辑，复用新增表单|
|`/admin/categories`|`AdminCategoryView.vue`|维护药品分类与版本|
|`/admin/interactions`|`AdminInteractionListView.vue`|维护相互作用条目与状态|
|`/admin/announcements`|`AdminAnnouncementListView.vue`|发布和下架站点公告|
|`/admin/ai-review`|`AdminAiReviewView.vue`|会话、消息、复核与删除|

## 4. 业务完成度与证据

下表前端简名对应第 3 节的同名目录及同名 JS/WXML。每行状态只覆盖该行能力。后端服务名称还可结合附录 A 追到 Controller，测试名称按附录 B 检索。仅做代码核对的行不视为已取得独立用例结果。

### 4.1 账号、档案、照护

|能力|状态|前端和 API|关联数据与判断依据|
|---|---|---|---|
|短信登录与自动开户|已实现|login，POST `/auth/sms/send`、`/auth/login/phone`|SmsCodeService 按场景、手机号查验；AuthService:337 先消费 LOGIN 码，再按查找列取用户或由 PhoneAccountService 建号，处理并发重复。users、sms_verification_codes。MiniprogramAuthTests|
|验证码与真实短信|部分实现|演示返回时显示并回填，正常有倒计时与错误提示|SmsCodeService:40–54、103–134、206 用 SecureRandom 生成六位、允许前导零；默认 300 秒、冷却 60 秒、每小时 10 次、尝试上限 5。只在模拟提供方且允许展示时回传。GatewaySmsProvider 可切换，真实送达未验证|
|手机号密码、首次设密、改密|已实现|login、profile，`/auth/login/phone/password`、`/me/password`、`/me/password/code`、`/me/password/set`|AuthService:98–147 校验已验证号码、已有账号及 password_set；PasswordAttemptLimiter 限制失败尝试；后台独立用管理员用户名。PasswordLoginThrottleTests、PasswordSessionTests|
|忘记密码|已实现|password-reset 三个 POST，见 PhonePasswordResetController|PhonePasswordResetService:39–100 仅已有账号，专用验证码、300 秒凭证、哈希存储、事务消费、手机号与会话版本匹配、旧会话失效。登录页恢复手机号，密码需重新输入|
|会话恢复、回跳与退出|存在问题|M/app.js、utils/request.js、login、profile|有效会话可在启动恢复；已过期或 401 走登录。用户退出清客户端，AuthController:112 的 logout 仅返回无内容。服务端单次注销撤销能力缺口见第 8 节|
|微信登录、账号内绑定与解绑|部分实现|AuthController、AuthService:390–566，M/utils/api.js、profile.js 有调用方法|后端支持身份交换、首次绑号、近期验证或补验、冲突处理与解绑；登录和我的 WXML 当前无对应普通用户按钮。微信订阅是另一条入口。test-wechat-account-link 通过不证明 UI 已开放|
|实名及个人资料|部分实现|real-name、profile，`/me`、`/me/profile`、`/me/real-name`、`/me/avatar`|昵称、账号展示、实名提交与状态刷新。RealNameService、IdCardValidator、模拟及网关提供方、AvatarStorageService。头像接口和上传测试存在，未将所有接口算作当前资料页可操作项。实名外部核验未验证|
|注销与账号清理|部分实现|后端提供 GET `/me/account-closure` 预检与 POST `/me/close-account`；小程序尚未接入注销入口|`AccountDeletionService` 在预检和删除事务内都校验全部有效照护关系，任一方存在未解除关系即返回冲突；经手公共药品/分类/版本等共享数据的账号另被阻断；仅删除真正 owned 或历史无主代管档案，已交接档案保留并把 `created_by`/来源引用改挂系统账号，不再按原 `created_by` 删除他人已接收数据。`ClosedAccountCleanup`、`AdminService.purgeClosedAccounts` 遇冲突跳过。`CarePermissionAndAccountClosureTests`。用户端仅有退出登录和关闭编辑弹层；V56 已提交、真实库执行未验证|
|新建与编辑档案|已实现|profiles → profile-create / profile-detail，`/medication-profiles`|MedicationProfileService:258–317、318–442、530 起。姓名生成标题、本人型唯一、照护型关系和紧急联系人校验、真实日期、身高体重、健康标签与文本。存在有效照护关系时，被照护人的结构性修改需全体照护人逐项给出例外授权（见下）；无关系或获例外时保持原流程。ProfileCreateTests、ProfileUpdateTests、test-profile-create|
|档案草稿、归档|已实现|创建页保存，列表继续填写，详情删除|MedicationProfileDraftService 按账号读写加密表单；创建时锁定、转正后移除。正式删除走 archive 并处理当前档案，区别于注销清库。ProfileDeleteTests|
|档案切换、角色视图|已实现|首页、提醒、问答、档案列表通过不同场景选档；`/me/current-profile` 后端另有能力|MedicationProfileService:83–174、220–252、477–495 按 ID 归并、关系与字段授权展示。档案列表/提醒页对无账号代管档案与家人账号授权档案做身份区分；`M/utils/profile-role.js` 提供纯函数。档案查看、问答选档和本人默认档案有不同作用域。test-ai-profiles、test-family-care-roles、test-profile-identity|
|个人药品资料|已实现|profiles → profile-medicine-edit，`/medication-profiles/{profileId}/medicines`|ProfileMedicineService:41–93 读取需可达，修改需归属或主要联系人并按照护权限判断；profile_medicines 与公共目录及计划分盒库存分开。细分可读范围见第 8 节|
|发档案、附计划、补发|已实现|family、profiles、profile-detail、plan-list；`/family/care-requests`、`/family/transferable-plans`、`/family/care-requests/{id}/plans`|FamilyService:294–547、CarePlanHandoff 处理资格、接收方、计划快照、事务、确认、拒绝及撤回。支持不同关系，无需按姓名匹配。CareRequestPlanShareTests、test-care-handoff|
|照护权限细分与自修改例外|已实现|关系授权接口 `PUT /family/relations/{id}/plan-permissions/{code}`、`/self-edit-permissions/{code}`、`PUT .../authorizations`；前端 family 按角色区分展示|V56 `care_permission_grants` 与 `CarePermissionService` 实现：照护人不得自行授予/扩大权限（`SELF_GRANT_FORBIDDEN`），有效判定同时排除照护人自写的旧行；后端保留被照护人逐项授权照护人的接口。照护人账号通过 self-edit 界面逐项允许被照护人自行修改，共 8 项，撤销立即生效；被照护人账号不生成或渲染功能授权开关，直接触发切换事件也不会调用授权接口。每项独立行、审计与有效期/撤销时间保留。`CarePermissionAndAccountClosureTests`、`test-family-care-roles` 覆盖相关规则|
|家庭待接收计划|已实现|family 页面「待接收用药计划」区，`GET /plan-invitations/pending`，点击进入 plan-code|PlanImportService.pendingInvitations 仅查询 recipient_user_id=当前账号、AUTHORIZATION、未接受未关闭且未过期的计划邀请；消息中心隐藏记录不影响待办可查，预览/接收接口仍重新核对权限与目标档案。CareRequestPlanShareTests、test-care-mode|
|传统邀请及角色遗留|部分实现|FamilyController 保留 invitations 创建、认领、接受、撤销；现用页面主流程为 care-requests|family_invitations 与 care_requests 共存。未发现独立医生或处方审核客户端。旧迁移与测试名不能用作现行医生业务验收|

### 4.2 计划、任务、库存、统计及触达

|能力|状态|前端和 API|关联数据与判断依据|
|---|---|---|---|
|计划录入助手|已实现|ai 内嵌、plan-entry 独立宿主，共用 M/components/plan-assistant/plan-assistant；手工表单、长文本、语音、包装、纸质、截图等入口|PlanImportService:70–114，`/plan-imports/manual`、`/extract`、`/extract-text`。模型提取走同意和校对，手工录入可绕开模型依赖。自动提取质量未验证|
|计划草稿与正式确认|已实现|保存为草稿、恢复、丢弃，正式确认走 `/plan-imports/{id}/confirm`|plan_imports 按 owner_id、purpose、profile_id 等区分。confirmed_result 防重，正式检查药品、剂量、周期、时点及库存，草稿允许不完整；保存/确认路径在必要时调用同药重叠硬校验。PlanWorkflowTests、test-plan-assistant-draft|
|用药冲突预检|已实现|plans 保存修订、plan-assistant 提交前调用 POST `/reminders/plan-conflicts/check`；返回 conflicts（阻断）和 warnings（确认后可继续）|`PlanConflictService` 用具体服药时刻计算实际区间：同一药品（按目录 ID、通用名或显示名归一匹配）实际时段重叠列为硬冲突；同一药品跨周期首尾间隔不足 24 小时警告；不同药品在同一时段或换药衔接间隔不足 24 小时且知识库 `medicine_interactions` 命中时警告；知识库无条目或名称不匹配则不报相互作用。保存/确认/修订服务端再次执行同药重叠 `requireNoOverlap`。`PlanConflictCheckTests` 6 项、test-plan-conflicts 通过。未覆盖暂停计划恢复时的再校验，见第 8 节|
|本人、未交接家人和授权后代录|已实现|录入页分标签，按类型与档案 ID 查看计划，目标通过 open-plan-list.js 和页面状态传递|PlanImportService:88–99、114–180，未交接与已授权账户走不同路径；有 VIEW_REMINDERS 的照护人可使用基础计划读取完成冲突检查。plan_invitations、plan_origins。test-plan-list-entry|
|计划邀请与核对|已实现|plan-code，`/plan-invitations/{code}` 及 accept / reject，发送方可撤回未接收邀请；入口为消息中心或家庭照护待接收计划区|PlanImportService:314–344、525–624 处理有效期、目标档案、版本和重复确认；`GET /plan-invitations/pending` 只返回当前账号待处理授权邀请。消息隐藏后仍可从家庭照护核对；核对/接收重新校验授权和目标档案。计划码无需用户手输|
|列表、历史和详情|已实现|plan-list、plan-history，`/reminders/plan-history` 和 `/{id}`|PlanHistoryRepository:56–101 过滤 care_pending、档案与状态，PlanHistoryController:26–34 另判服药记录权限。详情内展开，计划历史与事实分开；详情返回 `canStop`、`canTerminate` 等权限，暂停/恢复按提醒控制权限，永久停止计划要求满足终止条件，与仅停止提醒区分。test-published-management|
|编辑、送审和替换|已实现|plans、plan-list、calendar，`/reminders/plans/{id}/revision` 及专用周期、药品、时间接口|PlanImportService:345–445、550–612 与 ReminderService:823–858。已交接改动走接收确认，原地修订与换药新版本不同，plan_revision 防旧表单覆盖；提交前调用冲突预检，服务端保存修订时再次检查同药重叠。详见 5.3|
|启用、暂停、恢复、停止与撤回|已实现|计划卡、历史或日历按权限展示，pause / resume / enable / stop / stop-reminder / withdraw|ReminderService:932–1072、PlanImportService:370–396。暂停取消未来未执行任务，恢复从后续安排继续；`POST /reminders/plans/{id}/stop-reminder` 只关闭小程序提醒，`POST /reminders/plans/{id}/stop` 永久停止计划并保留历史，`withdraw` 校验发送方及收件人并发站内通知。暂停/恢复/启用当前不重新执行冲突预检。PlanDraftAndPauseTests|
|排程和未来首次提示|已实现|reminders、home、calendar，`/reminders`、`/reminders/calendar`|PlanImportService:633–668 按起止日、间隔与每日时间生成。ReminderService 的长期计划滚动分支另有窗口。列表区分今日计数和未来首条。RollingScheduleTests、CrossWeekReplayTests|
|确认、跳过、延后、补记|已实现|reminder-detail、提醒页快捷确认，`/reminders/{id}/actions`|ReminderService:336–435、549–674。授权、任务锁、状态条件和提前窗口；动作含 TAKEN、PARTIAL、MISSED、SKIPPED 及延后分支。服务支持的每个动作未必有独立按钮。ReminderConfirmWindowTests、ReminderDetailTests|
|服药事实和更正|已实现|records、reminder-detail，`/medication-records`、`PUT /reminders/{id}/intake`|列表需 VIEW_MEDICATION_RECORDS。更正和撤销需原记录人并检查有效记录，联动扣减与返还；旧事实可保留作废标记。ReminderService:466–505、1117–1130|
|分盒盘点、有效期与补货|已实现|录入页库存常展；plan-list 内库存编辑区，`GET/PUT /reminders/plans/{id}/inventory`|PlanInventoryService:39–221，校验档案、计划、药品、药盒、版本，旧盒不可漏交，补货新增盒。按可比单位合计和扣减。LowStockAlertTests、test-plan-stock|
|预测不足、低库存和临期|已实现|计划详情、消息中心、统计中的有效期清单；服务端重算与周期扫描|PlanInventoryService:226 起和 ReminderAlertService:165–305。区分数量不足与到使用日过期，低库存与缺口有状态，临期和过期去重；删除站内消息只隐藏收件箱记录，预警/缺口去重仍保留。外部触达未验证|
|漏服预警与家属规则|已实现|reminder-settings、消息中心，`/reminder-channels/preferences`|ReminderPreferenceService、ReminderAlertService:39–163。单次预警和自动标记指向执行人，同计划连续两次后才通知有授权且开启接收的照护人。MissedDoseAutoRecordTests、test-care-reminder-fixes|
|消息、角标和已读管理|已实现|notifications，`/notifications`、`/{id}/read`、`/read`、`/unread`、`/delete`、`/read-all`|`user_notifications.deleted_at` 软隐藏仅作用于当前账号本人消息；列表、未读数和全部读写均排除已删除行，重复删除幂等，不触碰他人的消息与业务记录；`/read-all` 覆盖最近 200 条之外的全部个人可见消息。消息中心支持全选、批量标未读、确认删除及长按切换；首页/我的通过 `utils/inbox-badges.js` 同步服务端未读数。V57 是否已在真实业务库执行未经本次验证。NotificationManageTests、CareRequestPlanShareTests、LowStockAlertTests|
|公告中心与阅读|已实现|消息中心公告入口 → announcements → announcement-detail，GET `/announcements`|`AnnouncementController` 只返回 `PUBLISHED` 且 `published_at <= CURRENT_TIMESTAMP` 的公告，按发布时间和 ID 倒序；公告中心展示摘要、刷新和本机已读状态，详情按 ID 从新请求匹配并处理下架、迟到响应和失败重试。阅读状态由 `utils/announcement-read.js` 按账号存本机，不作为服务端已读事实，也不跨设备同步。AdminAnnouncementTests、test-announcements-month|
|手机日历及文件导出|部分实现|reminder-detail 调用 wx.addPhoneCalendar；channels 下载 ICS；statistics 下载 CSV 后 wx.shareFileMessage|ReminderChannelController、StatisticsController、M/utils/api.js 与 request.js。接口和代码已接，权限、文件兼容、跨设备导入效果未验证|
|短信、微信订阅和台账|部分实现|channels、reminders，`/reminder-channels` 下的订阅、验证、发送开关及 deliveries|ReminderDeliveryScheduler、ReminderDispatch、WeChatReminderClient、SmsGateway。模拟、网关受理、失败与实际收到分别统计。ReminderDispatchTests、AdminDeliveryTests|
|自然月与报表|已实现|statistics，本月、上月、自定义、CSV，`/statistics`、`/statistics/export`、`/statistics/expiring`|StatisticsService:107–175，缺省起点为结束日期当月 1 日，结束日期默认今天。CSV 调用同一统计函数。StatisticsServiceTest、test-announcements-month|
|严格按时率和实际消耗|存在问题|statistics 页的「按时服药率」与报表耗用量|StatisticsService:214–266 依据终态统计 COMPLETED，未逐剂比较实际时间和计划时间，消耗按计划量估算。不能据此宣称严格的按时确认率或实际药品总消耗|

### 4.3 问答、录入、语音、设置

本节的模型类位置为 `J/ai/`。区分两种上下文尤其重要。页面帮助只需要页面和字段说明，档案问答会在服务器内检索经授权的数据。两者复用模型，但数据范围与历史记录不同。

|能力|状态|交互及接口|证据与边界|
|---|---|---|---|
|独立智能问答|已实现|`M/pages/ai/ai.js:340–400`，选择档案、快捷提问、文字或图片，POST `/ai/ask`|AiConversationService:95–210 做安全判断、取上下文、调用提供方、记录问答和来源。当前页普通发送等待整份响应。模型配置和实际回答质量未验证|
|AI 助手返回入口|已实现|`M/pages/ai/ai.json/wxml/wxss/js`、`M/pages/reminders/reminders.js`、`M/components/care-bar/`|AI 页采用自定义蓝色导航栏；仅当 `globalData.aiEntryFromReminder` 为真（从提醒页点击「添加/录入用药计划」）时显示左上角返回箭头，`onNavBack/leaveAssistant/switchToChat/onShow/onHide` 清理入口标记，返回或切换普通 Tab 后按钮消失；非该入口直接打开不显示；`plan-assistant` 白色头部返回已删除；care-bar 支持 `offsetTop` 避开自定义导航。test-care-mode、静态检查通过|
|授权检索和引用|已实现|问答标识当前档案，后端不接受前端自报的权限|AiAuthorizedContextRepository:49–104、160–213，档案与提醒读取分别核权，记录再查 VIEW_MEDICATION_RECORDS；根据分支组合健康字段、计划、任务、记录和本地资料。ai_sources、ai_citations。UserDataIsolationTests|
|药品说明书相关性|部分实现|目录详情和 AI 仅使用已发布版本|AiAuthorizedContextRepository:405–425 按药品选最新发布版本，但候选还受全局条数上限 5 限制。不能保证每次都包含问题涉及的药品。见 AdminLeafletTests|
|历史会话|已实现|`/ai/conversations` 查询、详情、改名、置顶、删除。小窗可在抽屉内恢复或新建|ai_conversations 按 requester_id、profile_id 隔离，ai_messages 存消息。页面帮助不等同于档案历史。历史能回显，不能由此证明模型理解所有历史轮次，当前提示构造主要使用问题和授权摘要|
|悬浮球和流式小窗|已实现|`M/components/ai-float-ball/index.*`、`stream.js`，底层 wx.request 分块，`/ai/ask/page/stream` 或 `/ai/ask/stream`|AiStreamController、AiStreamReader，处理 UTF-8、增量、结束与错误。自由拖动、边角调窗、键盘适配、收起及会话切换均有实现。消息中心/公告中心/公告详情新增独立 `scene` 标题。test-ai-float。真机层级、跨页坐标与输入法未验证|
|小窗默认资料边界|存在问题|`ai-float-ball/index.js:138` 以是否有 profileId 初始化 consult，页面帮助另走 `/ai/ask/page` 等|有档案时可能直接进入档案问答。没有把未保存的整张业务表单自动序列化，但后端可拼接授权摘要。若要求默认只问页面，用例需覆盖有档案页及切档时的初始选择|
|文字、相机及附件|已实现|`M/components/ai-composer/index.*`、`M/utils/ai-media.js`，文字限 500 字，可拍照、从相册或聊天文件选图，`/ai/images`|仅图像路径，支持 JPG/JPEG、PNG、WebP，限制 6 MB。ai_images、AiVisionClient。图片上传和发送问题有不同处理时点。AiImageInputTests、test-ai-composer-ui|
|语音转文字|部分实现|`ai-composer/voice.js`、`M/utils/recorder.js`、`audio.js`，POST `/ai/transcriptions`|原生录音，公共输入栏短按阈值 600 ms、最长 60 秒，松手识别回填，允许修改后手动发送。AiSpeechService 做格式、额度等检查，AiSpeechClient:50–76 调用外部识别。没有依赖 WechatSI 的当前链路，授权、上传、识别质量未验证|
|多模态计划提取|部分实现|`plan-assistant/plan-assistant.js:773、805`，先转文字或准备图片，再确认提取，校对后保存|PlanExtractionClient、AiVisionClient 和外部提供方独立于手填能力。同意发送给提取模型的勾选不覆盖更早的语音转写步骤。识别服务不可用时应保留手工路径|
|自动朗读与手动控制|部分实现|`M/utils/reply-speech.js` 请求后端 WAV，`ai-float-ball/playback.js` 请求后端 MP3 并排队；设置页、关怀整页朗读与喇叭共享偏好|AiReplySpeechController、LocalReplySpeech、ReplyMp3Service，完整文本后播报、停止和继续。关怀模式随包提示音已改为 18 条 MP3（`M/assets/care/`），整页动态文本仍由后端合成 WAV，与本地 MP3 共用播放权与语速设置。音频合成引擎、转码、微信解码和静音环境需分别验证，存在 2 项音频测试跳过|
|从建议自动写提醒|未实现|AiController 暴露 `/ai/suggestions/{id}/apply`|AiConversationService:408–421 只审计并返回旧的 `/reminders/new` 提示路径，未写计划或任务。当前小程序无该路由。保留问答只读边界，建议收敛旧契约|
|提醒规则与个人偏好|已实现|reminder-settings 显式保存预警设置，AI 开关即时本机生效|ReminderPreferenceService 与 user_reminder_channels 持久化服务端规则。开关、坐标、自动读的存储范围并不一致，详见第 6 节|
|全局关怀模式|已实现|普通设置进入，关怀页右上调整偏好、确认退出。首页五模块及 24 个业务页导航，非首页提供底部整页朗读条|M/utils/care-mode.js、M/components/care-bar/、M/components/care-read-dock/、M/utils/care-speech.js、M/utils/care-page-reading.js、M/utils/care-page-speech.js。代码与 Node 自动化测试已完成，微信真机效果未验证，详见第 7 节|

### 4.4 管理、运营与运行保障

后台组件全路径按 3.2 定位，接口入口集中在 `W/api/admin.js` 和 `J/controller/AdminController.java`，由 `J/security/SecurityConfig.java` 限制 ADMIN。管理服务常用 `J/repository/AdminRepository.java`、JdbcTemplate 和 audit_logs。管理端菜单隐藏不能替代服务端鉴权。

|功能|状态|前端 / 后端|判断依据|
|---|---|---|---|
|后台登录、用户与测试账号|已实现|管理员登录、用户列表、详情、测试账号，`/auth/admin/login`、`/admin/users`|AdminService:217–378，重置、驳回申请、测试账号、禁用与解禁，users、user_roles、password_reset_requests；管理员永久注销/清理复用 AccountDeletionService 的关系与共享数据保护，冲突时跳过。AdminUserManagementTests、AdminAuthorizationTests。用户端注销界面缺失另列|
|告警处置、审计与投递查询|已实现|后台 alarms、audit-logs、deliveries，`/admin/alarms`、`/admin/audit-logs`、`/admin/deliveries`|AdminService:147–216、438 起、908 起。security_alarms、alarm_actions、audit_logs、reminder_deliveries。运维告警与个人服药预警分开|
|药品、分类、相互作用|已实现|药品列表与表单、分类、相互作用，`/admin/medicines`、`/admin/medicine-categories`、`/admin/medicine-interactions`。小程序通过 `/medicines` 查询|AdminService:590–859，medicines、medicine_categories、medicine_category_versions、medicine_interactions、medicine_allergens。维护目录不等于提供临床处方。AdminCatalogTests|
|说明书维护|已实现|AdminLeafletListView，按药品查询与新增，按说明书 ID 编辑与切换状态|AdminService:1027 起，medicine_leaflets 同药版本唯一，DRAFT / PUBLISHED / RETIRED，发布审核人与时间，三个写入口清 medicineCatalog 缓存并审计。V55、AdminLeafletTests。部署库应用情况未验证|
|公告发布与下架|已实现|AdminAnnouncementListView，`/admin/announcements` → `/announcements` → 小程序公告中心/详情|AdminService:860–890，announcements 状态影响用户可见性；用户端列表额外过滤 `published_at <= CURRENT_TIMESTAMP`，未来定时公告在生效前不返回。公告阅读状态仅按账号存小程序本机，不把普通消息已读作为公告阅读凭据|
|问答审核|已实现|AdminAiReviewView，`/admin/ai-conversations` 及其消息、审核、删除|AdminService:931–1000 对会话执行管理操作，review_status 区分审核状态。AdminAiReviewTests。运维账号能接触敏感内容，应限制权限和留存|
|演示降级与真实后台|部分实现|`W/api/request.js`、`W/mock/dataset.js` 与说明书页|演示会话有专用回退条件，部分新功能要求真实服务。模拟会话的结果不能证明数据库写入或已产生审计|
|敏感字段与缓存|部分实现|CryptoService、DemoModeGuard、application.yml、scripts/start.ps1|有 AES 加密、旧开发数据兼容与模拟模式限制。运行密钥策略、全量重加密、Redis 命中和多实例失效未验证|
|独立医生、处方审核、Web 会员端|未实现|当前路由和 Controller 无相应完整操作链|V27、V31、V32 等迁移有退役清理，旧测试、表名和遗留注释不算现有模块。属于当前范围外，不建议直接恢复|

## 5. 数据、权限与完整业务链路

### 5.1 从迁移还原模型

依据 `database/migrations/V1__initialize_medication_reminder_schema.sql` 及后续增量 SQL、各 Repository 的实际查询和 `backend/src/test/resources/isolation-schema.sql`。以下是核心关联，包含代码关联，不把每个 ID 都视作数据库外键。文件最高版本为 V57；V56 已在 `09f0d93` 提交，V57 为当前未跟踪迁移。实际实例的 Flyway 历史、校验和及脏数据未验证；V57 若未执行，所有带 `deleted_at` 的消息查询会因缺列报错。

|对象与表|关键字段及关系|读写要点|
|---|---|---|
|users、roles、user_roles|用户 id、status、password_hash、password_set、phone_hash、id_card_hash，角色映射|账号认证、状态与版本校验。查找摘要与可解密内容用途不同。V36、V37、V45、V47|
|sms_verification_codes、password_reset_grants、login_logs、phone_verification_events|账号或号码、用途、有效期、尝试和消费状态|登录、设密、重置和验证使用各自约束，重置凭证不能代替登录。历史 refresh_tokens 建表不代表当前小程序有自动续期协议|
|medication_profiles、medication_profile_drafts|id、profile_type、owner_user_id、primary_contact_user_id、created_by、source_profile_id、status|当前归属、原创建人和联系人分离。健康字段和草稿敏感内容需按权限读取。V39–40、V46、V48|
|family_relations、care_authorizations、care_permission_grants|关系以 profile_id 与 related_user_id 构成；旧表 care_authorizations 保存历史授权码；V56 新表按 family_relation_id、grantee_user_id、permission_code、granted_by、expires_at、revoked_at 记录逐项授权，唯一键为（关系、受益人、权限码）|关系成立不代表默认拥有全部操作。照护人权限可来自旧表合法行或新表，但 `granted_by` 为照护人本人的行不生效；被照护人自行修改例外需每一位有效照护人分别授权。旧 family_invitations 与新申请分开|
|care_requests|requester_id、target_user_id、offered_profile_id、profile_id、relation_id、status、expires_at、plan_bundle、plans_only、start_reminder|一条待处理请求可以只交接档案、带计划或补发计划。V41–44、V50、V52|
|plan_imports、plan_invitations、plan_origins|草稿与目标、接收账号、target_profile_id、confirmed_result、accepted_result、base_plan_id、base_revision、change_kind、before_json|草稿、接收确认和计划来源分离，V22、V29、V44、V53。邀请 ID、草稿 ID 和已生效计划 ID 不通用；待接收列表直接查当前 recipient 未接受、未关闭且未过期授权邀请|
|medication_plans|id、profile_id、medicine_id、created_by、start_date、end_date、schedule_rule、status、reminder_enabled、care_pending、shared_by、withdrawn_at、plan_revision|一档案可有多份同药计划，提醒开关和是否待交接独立。版本控制与库存 stock_revision 分开；冲突预检读取 ACTIVE、非 care_pending、未删除且未过期的计划|
|reminder_tasks → medication_records|任务 plan_id、scheduled_at、source_task_id、postponed_until、status；记录 reminder_task_id、actor_id、action、actual_at|一份计划对应多次任务，延后任务可追溯原时点，事实更正要识别有效记录。统计不能直接按关联行数累加|
|profile_medicines、medicines、medicine_leaflets|档案药品属于 profile_id，目录药品按 medicine_id 关联版本 version_label、status、reviewed_by、published_at|档案资料和公共说明书不会直接变成计划药盒。V38、V55。分类、相互作用及过敏原是补充资料|
|plan_stock_boxes、plan_stock_drafts、plan_stock_allocations|盒 id、plan_id、medicine_id、quantity、unit、expiry_date、loose、package_size；草稿键为计划和账号；分配键为 record_id 和 box_id|V51 按盒管理，记录分配用于返还。盒关联计划、分配关联盒和事实且有级联删除，评估物理清理时要纳入|
|plan_stock_issues、low_stock_latches、reminder_alerts、missed_dose_streaks|计划和风险类型、episode、first_short_date、amount、unit；连漏按 profile_id 和 plan_id 计数|缺口解除、低库存再次触发、消息已读和家属连续漏服通知分别维护。V28、V35、V49、V51；消息软删除不影响这些去重状态|
|user_reminder_channels、reminder_rule_exclusions、reminder_deliveries|user_id、预警开关与时间、snooze_minutes / count、subscribe_credits；任务和原时点快照；投递关联 alert_id、profile_id、subscription_id|账号规则、旧时点豁免和渠道投递各有职责。V23、V49、V51、V54|
|user_notifications、announcements|个人消息与目标账号、category、title、body、link、read_at、deleted_at、created_at 及收件箱索引；公共公告是 id、title、content、status、published_at|个人消息归账号，列表/未读/标记只处理 `deleted_at IS NULL` 的本人行；隐藏只写 `deleted_at` 不改业务表。公共公告按 `PUBLISHED` 且已到发布时间实时查询；公告已读由小程序本机按账号保存。V18、V34、V57|
|ai_conversations、ai_messages、ai_images、ai_citations、ai_sources|requester_id + profile_id、会话状态和 review_status、消息和引用|历史按请求人和档案隔离。审核、删除及图片访问各有额外边界|
|audit_logs、security_alarms、alarm_actions|操作者、动作、对象与结果、处置轨迹|管理操作与用户收到的提醒分开。V33 系统动作还需与真实操作者区分|

### 5.2 权限如何生效

1. `J/security/SecurityConfig.java` 放行认证前缀、健康和文档等路径，`/api/v1/admin/**` 必须 ADMIN，其余默认认证。JwtAuthenticationFilter 与 JwtService 检查登录身份。认证前缀下的具体身份操作仍应检查方法内约束。前端选择、按钮显隐和传入的 ID 不能授予服务端权限。
2. `MedicationProfileService:110–174、196–217` 把“本人档案”“当前账号拥有或主要联系”“仍在代建维护”和“家属获授权”分开。本人判断检查所有者，较宽的 isOwnProfile 还覆盖主要联系人。存在有效照护关系时，被照护人的结构性修改（档案信息、档案药品、计划药品、计划周期、提醒设置、自建计划增删、紧急联系人）需每一位有效照护人通过 `care_permission_grants` 逐项给出例外授权；照护人的结构性操作需由档案一方授权，且 `granted_by = related_user_id` 的自授权行在 `CarePermissionService` 中被排除。正常确认服药等日常操作不受结构性限制。档案同 ID 去重，不用称谓、姓名、联系人号码判断归属。
3. `FamilyService:591–640` 的 `planGrant` 禁止照护人开启自身权限（返回 403 `SELF_GRANT_FORBIDDEN`），允许照护人关闭自己已有权限；被照护人可通过后端接口调整授权集合或逐项开放。`selfEditPermission` 只允许该关系的照护人把某项“允许被照护人自行修改”的例外授予档案本人，撤销立即生效。更新接口写审计；前端 family 只在照护人账号渲染 8 项 self-edit 开关，被照护人账号不显示功能授权开关，界面显隐不替代服务端鉴权。
4. 查询提醒、读取服药记录、统计和问答不是同一个权限入口。ReminderService:102、1122 分别检查提醒和记录。StatisticsService:62、121 检查提醒。AiAuthorizedContextRepository:123–130 对档案问答检查档案及提醒权限，取事实另按记录权限。计划冲突预检允许对目标档案有 VIEW_REMINDERS 或 ADD_OTC_REMINDER 的账号调用，用于发送前比对。站内消息删除、已读和未读只允许操作当前登录账号自己的 `user_notifications` 行；服务端返回字段是否应进一步收紧见第 8 节。

|接口组（路径前缀）|认证/角色要求|对象级与业务校验|现状与备注|
|---|---|---|---|
|`/api/v1/auth/**`、`/api/v1/health`、Swagger/Actuator 健康|`SecurityConfig` 放行认证前缀、健康与文档；`/auth/admin/login` 校验管理员身份|验证码、密码、账号状态、登录限流和验证码/重置凭证用途由 AuthService 等内部处理；`/auth/logout` 只是返回成功，未吊销服务端会话|`/auth/password-reset-requests` 及各登录/绑定入口公开可用；`/me/wechat/*` 部分无当前小程序 UI|
|`/api/v1/admin/**`|JWT 且必须 ADMIN|AdminService 方法内再校验管理员及对象，写审计；注销/清理走 AccountDeletionService 的关系/共享数据保护|公告、说明书、分类、相互作用、AI 审核、投递、审计、用户管理；管理端 15 个视图可覆盖主要功能，部分接口为历史/扩展用途|
|`/api/v1/me/**`、`/api/v1/avatars/{fileName}`|JWT 登录|AuthService/用户设置只操作当前账号；头像按归属读取，不靠 URL 猜测权限|当前工作区含 `GET /me/account-closure` 与 `POST /me/close-account`；小程序尚未接注销界面；`PUT /me/profile`、改密、实名等按登录账号|
|`/api/v1/family/**`|JWT 登录|FamilyService 校验有效关系、档案可达、请求状态、接收账号及授权主体；`planGrant` 禁照护人自授权；`selfEditPermission` 只允许对应关系照护人|`care-requests` 为主流程；`invitations*` 为旧邀请通道；`plan-permissions` 保留为后端授权接口，`self-edit-permissions` 已接照护人账号开关，被照护人账号无功能授权开关；`pending` 仅返回当前 recipient 未过期邀请|
|`/api/v1/medication-profiles/**`、`/plan-imports/**`、`/plan-invitations/**`|JWT 登录|MedicationProfileService、ProfileMedicineService 按 owner/主要联系人/关系授权/CarePermissionService 判定；PlanImportService 校验草稿 owner、目标档案、邀请收件账号、有效期、plan_revision 与 conflicts|档案、药品、草稿/确认、计划邀请、待接收列表；`/plan-conflicts/check` 另属 `/reminders` 前缀；计划码/邀请与 `care_requests` 并存但用途不同|
|`/api/v1/reminders/**`|JWT 登录|ReminderService/PlanInventoryService/PlanHistoryRepository 按提醒、记录、计划控制与结构性权限分别校验；确认/撤销校验任务锁、窗口、记录人；冲突预检需目标档案查看/新增权限|含计划查询、修订、周期/药品/时间编辑、暂停/恢复/启用/停止提醒/永久停止、库存、日历、冲突预检；详情 `canStop/canTerminate` 决定前端按钮|
|`/api/v1/medication-records/**`、`/api/v1/statistics/**`|JWT 登录|服药记录需 VIEW_MEDICATION_RECORDS；统计当前按提醒权限读取（见风险 P1）；CSV 与页面同源|记录查询、统计与导出、临期清单；指标口径仍需确认|
|`/api/v1/reminder-channels/**`|JWT 登录|ReminderPreferenceService/渠道控制器校验账号、目标档案可达与验证码；订阅次数、投递、回执按账号/任务作用域|订阅、号码验证、偏好、投递、ICS；真实短信/微信送达未验证，模拟投递与真实渠道分别记录|
|`/api/v1/notifications/**`、`/api/v1/announcements`|JWT 登录（公告不匿名放行；`/auth/**` 以外的 anyRequest 均需认证）|NotificationService/Repository 仅允许当前账号本人未删除行；批量隐藏返回本人受影响数；公告只读取 `PUBLISHED` 且 `published_at <= CURRENT_TIMESTAMP`|个人消息 `/{id}/read`、`/read`、`/unread`、`/delete`、`/read-all`；公告列表为实时公共内容但需登录，阅读状态仅小程序本机；两套已读不能混淆|
|`/api/v1/ai/**`、`/api/v1/ai/reply-speech/**`|JWT 登录|AiConversationService/Repository 按 requester_id + profile_id 隔离会话；AiAuthorizedContextRepository 按档案/提醒/记录分别核权；流式接口同鉴权；图片/语音按上传归属|问答、页面帮助、流式、历史、图片、转写、语音合成；`/ai/suggestions/{id}/apply` 只返回旧路径且无小程序入口，历史遗留；模型/转写外部调用需单独验收|
|`/api/v1/reminder-channels/deliveries`、`/api/v1/admin/deliveries` 等投递查询|JWT；管理员路径需 ADMIN|按账号/管理员范围查询，不把网关受理当实际送达|投递台账、模拟短信/站内记录与外部送达必须分别说明|

**历史、未接通与重复接口提示。** `POST /ai/suggestions/{id}/apply` 当前只审计并返回旧跳转，不是可用的写入链路；`/family/invitations*`、`/me/wechat/*`、`/auth/logout` 仍保留但当前小程序主流程未使用或仅部分使用；计划修订同时保留整体 `revision` 与周期/药品/时间等专用接口，家庭计划发送同时有 `care-requests` 与 `plan-invitations` 两条路径，前端和验收应明确入口，避免将历史接口或控制器存在等同于已接通。

### 5.3 从建档到提醒与记录

|阶段|关键动作与状态|边界和回查路径|
|---|---|---|
|建档|本人创建本人档案，代建家属档案可处于尚未认领状态。草稿不进入正式列表查询和排程|MedicationProfileService、MedicationProfileDraftService。分清 profile_id、创建账号及未来接收账号|
|发送|发送人选择接收账号、档案及可选计划和提醒方式。FamilyService 校验资格、目标、关系和计划范围，照护申请有效期按 7 日规则|FamilyService:294–429，care_requests。查看消息或标已读不会完成接收|
|接收和授权|接收人确认，事务内建立或衔接关系。MedicationProfileRepository.claimDependent:51–56 更新原档案归属及主要联系人，保留原创建人|FamilyService:465–547。当前交接复用同一 ID。V42、V46 的旧副本字段说明只表明历史方案，不可据此合并同名档案|
|附带和后发|CarePlanHandoff:131–183 交接时把相关计划置待发送、关提醒并处理待执行任务，再对核验过的选中项解除 care_pending。未选计划与已接收但未启用的计划有区别|未接收的计划不能用“提醒关闭”简单代替。授权后可用 plans_only 补发。已接收且未启用时列表应可见，提醒清单不生成待服任务|
|另一种计划入口|PlanImportService:314–344、525–624，已有档案下代录、修订或替换走计划邀请，时效 72 小时，核对目标与结果，确认后生效；接收方待处理项也可从家庭照护页进入|不要把 plan_invitations 和 care_requests 的状态混查。`GET /plan-invitations/pending` 仅列当前账号未过期的授权直发邀请，删除消息不影响该列表。EDIT 原计划修订，换药或替换可关联前计划，拒绝或待确认不应提前切换|
|回执和列表|`M/utils/care-receipt.js` 按结果定位提醒 Tab、plan-list 或 profile-detail。提醒页校验目标档案后刷新计数、筛选和清单|PlanHistoryRepository:56–101、ReminderRepository:125–138。排查时顺序核对接收人、档案 ID、计划 ID、待交接标志、开关、日期、实际任务和页面参数|
|冲突预检与保存|计划录入助手、plans 编辑页在提交前请求 `POST /reminders/plan-conflicts/check`；服务端在新建/确认导入/原地修订时调用 `requireNoOverlap`|PlanConflictService 以具体服药时刻计算实际区间：同药且 ACTIVE、未删除、非 care_pending、未过期计划重叠时阻断；同药跨周期不足 24 小时和不同药同周期/24 小时衔接有相互作用时返回警告，前端可确认后继续；保存路径只硬阻断同药重叠，其余为提示。暂停或停用的计划不在既有计划集合中，恢复/启用未重新预检，见第 8 节|
|排程和变更|PlanImportService:633–668 依据生效范围、频率和时点排程。暂停取消后续待执行项，恢复从后续开始；停止提醒、永久停止计划、定向撤回与删除不能共用同一个状态判断|ReminderService:932–1072。计划详情由服务端返回 `canStop`/`canTerminate` 控制按钮；照护人具备 VIEW_REMINDERS 可做基础计划操作，结构性修改仍按 V56 权限。旧记录通过原任务保留。多种修改入口并存，需回归旧版本、并发确认、已暂停时批准修订、恢复时的冲突和跨日场景|
|确认与更正|核身份、记录权限、时窗与当前状态，再写入事实、更新任务、扣可匹配单位的实际数量，后续纠错按记录分配反向调整|ReminderService:336–505。普通确认有提前 120 分钟上限等条件。历史显示、补记与库存重新计算必须用相同原任务定位|
|不足和预警|以剩余任务预测，每个日期优先匹配到时未过期且单位可比的早到期药盒，预测不实际扣减。补货重算，消息已读或软删除不消除风险|PlanInventoryService:171、226 起。单位归一有限，例如 ml 与毫升，不根据药名推断规格换算。未知库存需盘点；散装有少于半盒及短期确认条件，未见统一短期天数定义|
|消息与业务待办|业务动作写入 user_notifications；用户在消息中心单条/批量已读、未读或软删除；删除只写 `deleted_at`，不删业务记录；首页/我的角标读取服务端未读快照|`NotificationRepository` 所有收件箱查询过滤已删除行，`hideBatch` 限定 user_id；被隐藏的家庭申请和待接收计划仍可在家庭照护页查到，相关预览/接收接口再次鉴权。公告独立查询、本机记录已读；V57 需真实库验证|

### 5.4 定时与触达边界

- `J/config/QuartzConfig.java:43–158` 实际注册六个 Job。ReminderDeliveryJob 与 MissedDoseAlertJob 各每 30 秒扫描；LowStockAlertJob、ExpiryAlertJob、PlanImportCleanupJob 各每 21600 秒。清理针对超过 7 天的待处理计划导入，不能外推为所有草稿均 7 天过期。RollingScheduleJob 每天 00:30 处理长期排程，存在 7 天窗口和 3 天阈值分支，并非所有计划统一只生成 7 天。
- `ReminderPreferenceService:18–90` 默认预警 90 分钟，可选范围 5–1410 分钟，系统标记时间固定比预警晚 30 分钟。稍后提醒与手动延后合计上限 2，设置校验最后一次不晚于预警，执行时与预警重合的稍后提醒让位。`ReminderAlertService:82–114` 有预警发送时间时以实际发送时点再加 30 分钟，调度延迟可能改变标记时间。关单次预警不等于停用系统标记。
- `ReminderAlertService:127–163` 按档案和计划维护连续漏服，两次达到门槛后检查有效照护授权、接收开关并排除执行人，用已通知标记去重。未记录预警和系统标记应分开展示。更正后跨天重算仍需专项回放。
- 低库存阈值回退值为 5，可按计划维护。到期当日仍与过期分开，临期判断有 30 天窗口。用户看到站内消息要看 user_notifications，发送结果看 reminder_deliveries，实际微信和短信到达须单独实测。

## 6. 通用能力与跨页面状态

### 6.1 生命周期、网络与导航

|范围|实现位置和行为|后续开发约束|
|---|---|---|
|登录态|`M/app.js:13–105` 在 onLaunch 恢复 medremind.session.v1，onHide 记后台时间。启动或 onShow 检测后台满 5 分钟会清本地会话，凭证自身也会过期|普通页面刷新与后台超时须分开复现。不能只看 JWT 的到期时间推断下次仍免登录|
|请求和错误|`M/utils/config.js` 处理运行环境和本机覆盖，`request.js` 统一鉴权、响应和会话变化校验，`api.js` 集中业务封装。流、文件上传下载另有调用|新增页面复用 requireSession、401 回登录和原目标恢复，核对文件及 SSE 分支。切换账号后拒绝旧响应|
|选档和跳转|globalData 中 user、profileId 是基础状态，activeReminder、aiEntryMode、aiEntryFromReminder、aiBackTo、carePlanTarget、pendingDraftId、reminderProfileId 等承载业务意图。`M/utils/open-plan-list.js`、`care-receipt.js` 处理跨页参数|业务意图应使用后即清。不能把临时查看家属档案写成永久本人档案，不能从无授权档案悄悄回退|
|AI 返回入口|`M/pages/reminders/reminders.js` 点击「添加/录入用药计划」时写入提醒来源标记后切到 AI Tab；`M/pages/ai/ai.js` 在 `onShow/onHide/onNavBack/leaveAssistant/switchToChat` 检查并清理标记|返回键只在提醒入口进入时显示；直接点底栏 AI、从其他页进入或返回后不显示。不得把返回状态存成账号级偏好，也不得保留失效的返回页|
|首页、我的与角标|`M/pages/home/home.js`、`M/pages/profile/profile.js` 通过 `M/utils/inbox-badges.js` 订阅同账号的消息中心未读变化；消息中心列表/未读/操作成功后发布新计数|公告未读独立显示在公告入口，不计入首页和我的个人消息角标；公告接口失败不清零个人消息未读。切换账号时按账号校验监听所有权|
|首页和提醒刷新|`M/pages/home/home.js:52–111` 优先本人或当前档案，在可选范围有限时另有兜底。`reminders/reminders.js:105–149` 校验指定 ID 并刷新。`M/utils/reminder-doses.js` 归并剂次|切档、返回和异步加载要同时关注页面标题、计数、列表及过期响应。首页默认档案不一定是刚在档案列表中查看的对象|
|导航与视觉|`M/custom-tab-bar/index.*` 管理四个 Tab、选中态和实际高度上报。`M/pages/home/home.wxss` 已修复今日待服药与家属档案卡片间距；`M/app.wxss` 定义卡片、按钮、标签等，页面和组件存在局部 WXSS|原生 Tab 只对已注册目标使用 switchTab。自定义组件样式隔离、局部 px 与 rpx、固定栏和安全区都要单独核对|
|组件挂载|`M/app.json` 和各 WXML。23 个页面模板直接包含悬浮组件，plan-entry 由 plan-assistant 宿主覆盖，AI 页按模式切换，登录和重设密码无悬浮入口；24 个业务页挂 care-bar，22 个非首页业务页挂底部整页朗读条|组件为页面实例，共享开关和坐标，不是一个跨所有页面永久存在的聊天对象。页面隐藏、组件销毁时注意取消请求、释放监听和录音|
|表单复用|`M/utils/profile-fields.js`、`plan-stock.js`、`format.js`、`profile-role.js`，`M/components/plan-assistant/`|表单未提交值、服务端草稿、正式记录是三个层次。页面 onShow 不应直接重置未保存表单。档案和计划草稿不能混用|
|后台状态|`W/stores/`、`W/api/http.js`、`W/api/request.js`、`W/router/index.js`|Pinia 和后台会话由 Web 独立管理。小程序设置及登录缓存不与后台共享|

### 6.2 各项设置究竟保存在哪里

- 服务端预警设置通过 `M/pages/reminder-settings/reminder-settings.js:37–122` 加载快照、比较 dirty、校验和显式提交，失败保留输入。保存在 user_reminder_channels。库存数量、阈值、药盒日期属于具体计划。
- 站内个人消息的已读、未读和软删除保存在服务端 user_notifications，首页/我的角标通过 `M/utils/inbox-badges.js` 同步；公告已读状态由 `M/utils/announcement-read.js` 按登录账号存本机设备，不随账号跨设备同步，也不能作为服务端公告已读证明。
- `M/utils/ai-float.js:3–111` 将启用状态和坐标按当前账号分键存入设备，初始关闭；另有 float_ball_pos 与归属标记。`ai-float-geometry.js` 负责视口限制，临时收窄时应区分显示坐标和已存坐标。悬浮聊天内容属于组件实例，档案历史另从服务端取。
- 自动朗读未设置时默认开启，独立问答、悬浮窗及两套设置共用 `M/utils/ai-float.js` 的读写与通知。当前账号通过 `M/utils/care-mode.js` 保存偏好，原设备键 autoSpeakAi 在首次识别账号时迁入。退出登录清除会话与临时缓存，通过白名单恢复本机关怀偏好。悬浮球本身的开关和位置仍沿用原存储周期。

### 6.3 AI 与音频复用界线

- `ai-composer` 统一输入事件、录音手势和媒体，父级决定发送路径和会话标识。独立问答普通 HTTP 与小窗 SSE 共享权限和内容服务。切档应同时清理旧会话标识、迟到的流、待播音频和图片引用。模型不可用时应保留文字和人工操作路径，不得把本机有配置等同于服务可用。
- 语音录入沿“设备录音 → 自有后端 → 配置的识别提供方 → 可编辑文本”。问答和提取服务可向配置的模型提供资料。麦克风授权、对处理目的的说明、模型资料选择和服务端档案权限各自独立。输入、文字回复自动读和未来的按钮名称读应是三个独立行为。
- 语音输出沿“完整回复 → 后端本地合成 → 小程序音频上下文”。`AiReplySpeechController` 限制文本长度，`LocalReplySpeech` 有 Windows SAPI 与支持普通话的命令行引擎分支；`ReplyMp3Service` 依赖 FFmpeg，临时 MP3 有访问者校验、120 秒期限和 24 份上限。WAV 与 MP3 播放器并存，长队列、页面切换与录音抢占需统一协调。

## 7. 关怀模式开发进度与验收（2026-12-29 核验）

### 7.1 操作入口和行为

1. 普通模式进入「我的 → 设置 → 关怀模式」。如有未保存的预警修改，先提示保存，避免跳转丢失。首次默认大字，后续恢复当前账号的选择。首页右上角的「设置」打开关怀专属窗口，切换立即生效，点「完成」收起。
2. 关怀首页展示档案、今日待确认数量、下一次提醒和重要未读消息。点击「朗读功能」依次读出五个模块，点击「停止朗读」结束。切页不自动重读。用药管理可展开子入口，「更多服务」保留我的、普通业务设置和统计。首页今日待服药卡与下方档案卡已在 `ab9a79e` 增加间距，避免贴合重叠。
3. 子页栈内显示「返回」，Tab 或单页栈显示「首页」。点击「退出关怀模式」需确认，取消保持原状，确认仅切布局，不清登录、不重建表单、不执行任何服药或授权请求。AI 页自定义导航栏的返回键与关怀工具栏通过 `offsetTop` 错开，避免遮挡。
4. 非首页、非 AI 页的关怀业务页底部显示「朗读本页」按钮，按 `utils/care-page-reading.js` 的视觉顺序读取当前可见页面内容；页面切换、隐藏和播放抢占会停止并清理音频。全页朗读受「功能模块朗读」开关控制，文本仅包含界面、当前账号称呼和可见摘要。
5. 模式开关、字号、模块朗读、倍速和 AI 自动朗读按账号保存在本机，不提供跨设备同步。已有设备级自动播报值没有历史归属信息，兼容时归首次读到该值的登录账号。关怀模式和普通模式共用一个 AI 朗读开关。模块点读与成功提示受「功能模块朗读」控制，试听可以独立触发。

### 7.2 已落地的代码

|能力|状态|涉及文件与实现|
|---|---|---|
|账号级状态和入口|已实现|`M/app.js`、`M/utils/care-mode.js`、`M/pages/reminder-settings/`。本地 care.preferences.v1 只接受结构化显示偏好。Page 的 onLoad、onShow、onHide、onUnload 包装保留原回调。切换偏好通过订阅同步，不重跑页面业务加载|
|全局导航|已实现|`M/app.json`、`M/components/care-bar/index.*`、`M/custom-tab-bar/index.*`、24 个业务页 JS 与 WXML、22 个非首页业务页的 `care-read-dock`。保留四条 Tab 和全部原路由，关怀版不渲染原 TabBar。首页按菜单胶囊和状态栏留空，原生导航子页使用内容区顶部；AI 自定义栏通过 offsetTop 预留|
|今日服药|已实现|`M/pages/home/` → reminders → reminder-detail。沿用首页接口、选档 ID、剂次归并、今日计数、查看/确认权限、补记、延后和订阅逻辑。提醒工具收纳到更多。成功记录后才触发固定语音。首页两卡间距已修正|
|用药管理|已实现|profiles、profile-detail、plan-list、plans、records、calendar 等复用原数据源。使用当前 profileId，未选择时先由档案入口选择。库存编辑继续使用既有计划和药盒 ID；无账号代管与家人账号授权身份标识已区分|
|AI 问答与录入|已实现|`M/pages/ai/`、`M/components/ai-composer/`、`plan-assistant/`。输入方式有明确语音和键盘文字，中文整句分段只影响阅读。保留历史、图像、手动发送、档案校验与原模型。关怀模式从录入回到问答时保留已挂载表单并隐藏其悬浮入口；AI 返回键仅提醒入口显示|
|家庭照护|已实现|family、plan-code、`M/utils/care-receipt.js`，原有关系、申请、核对、接收及按授权显示的联系方式；新增「待接收用药计划」独立读取待处理计划邀请，消息隐藏后仍可核对。计划接收成功才朗读回执。没有增加拨号、读取完整号码或新的代操作权限。后端照护权限与注销保护见 4.1、5.2|
|消息与预警|已实现|notifications、announcements、announcement-detail、`M/utils/care-notices.js`、`M/utils/care-page-reading.js`。消息中心只含个人消息，支持批量管理、删除和双态回顶；公告拆到公告中心并带未读点。未读申请与预警优先，未读个人消息数为首页/我的角标；公告阅读状态按账号存本机。后端部分消息共用 SYSTEM 类别，使用标题、跳转链接与未读标记辅助排序，不代表实时申请状态，也不改变已读或风险解除规则|
|两档排版|已实现|`M/app.wxss` 和局部样式。正文 17 / 20 px，重点信息 24 / 26 px，主要按钮通常至少 52 px，工具按钮至少 48 px。针对剂次卡、档案表单、弹层、消息、公告中心、历史及输入组件单独适配。全端可见性待验证|
|悬浮问答|已实现|`M/utils/ai-float.js`、`ai-float-geometry.js`、`M/components/ai-float-ball/`。不扣除已隐藏底栏的高度，关怀小窗提高最小宽高并限制在视口内，键盘空间不足时优先输入。保留原生自由拖动和蓝球图标；新增公告相关 scene 标题|
|点读与高亮|已实现|`M/assets/care/` 含 8 个 SVG、18 条本地 MP3 固定提示音；原 WAV 已在 `41f77e8` 替换以压缩包体积。`M/utils/care-speech.js` 使用稳定标识，onPlay 后高亮，onEnded 切换，暂停、错误、离页和中断清理。整页动态文本通过 `care-page-reading.js` 按视觉顺序生成，`care-page-speech.js` 对固定项播放本地 MP3、对动态项请求后端合成 WAV，失败跳过动态项并提示|
|共享音频与语速|部分实现|`M/utils/speech-focus.js`、`reply-speech.js`、`care-page-speech.js`、`M/components/ai-float-ball/playback.js`、`ai-composer/voice.js`、`plan-assistant/plan-assistant.js`。统一播放权和过期回调保护；启用时为本地 MP3、AI WAV / MP3 设置 0.8、1.0、1.2 倍并检查读回，不支持时提示。真机可听语速和系统中断未验证|

**语速依据。** [微信小程序官方 API 类型定义](https://github.com/wechat-miniprogram/api-typings/blob/master/types/wx/lib.wx.api.d.ts#L7150-L7153) 对 InnerAudioContext.playbackRate 标注基础库 2.11.0 起、范围 0.5–2、Android 6 及以上。本机开发工具私有项目配置为 3.18.1。API 范围和属性读回不能证明所有机型的解码器都会正确调速。本轮未改后端合成协议。若真机出现属性可写而音频速度不变，再评估在 AiReplySpeechController、LocalReplySpeech、ReplyMp3Service 中选配服务端倍速，与客户端互斥，避免二次变速。

### 7.3 验证记录与剩余事项

|环境|实际结果|证据和边界|
|---|---|---|
|Node 与静态校验|2026-12-29 本次只读运行：`node .tmp/check-miniprogram.js` 输出 `STATIC CHECK OK`；`node --test scripts/test-*.cjs` 共 25 个脚本文件、199 项通过、0 失败、0 跳过|包含新增的 `test-care-mode.cjs`、`test-notifications-manage.cjs`、`test-plan-conflicts.cjs`、`test-profile-identity.cjs` 等。合成账号与虚构档案验证消息/公告/照护/计划/关怀路由与失败分支；音频为模拟播放器事件和属性测试。2026-12-28 的 21 组 170 项为历史结果，不与本次重复相加|
|开发者工具编译器|2026-12-28 使用随工具安装的 wcc、wcsc 分别编译当时 30 份 WXML、31 份 WXSS，退出码 0；本次未重跑编译器，新增公告中心页尚需在微信开发者工具编译确认|只验证模板和样式编译，不验证交互。微信开发者工具交互模拟、二维码预览、上传均未验证|
|布局抽查与文件|2026-12-28 对首页、提醒卡、日期输入区等做 320 / 375 / 430 px 与两档字号共 24 组离线溢出检查，未检测到元素溢出；现包内关怀提示音 18 条 MP3、8 个 SVG。本次未重新做离线布局抽查|抽样使用转换后的 HTML 与 WXSS，不覆盖全部微信原生控件；音频文件可读不代表手机已播放|
|后端 H2 隔离测试|2026-12-29 11:17–11:18 同批 45 个测试类、328 项，326 通过、0 失败、0 错误、2 跳过（`AiStreamReaderTest`、`UserDataIsolationTests` 各 1 项缺 TEST_MP3）；覆盖照护权限/注销、计划冲突、消息管理/删除、公告生效时间等当前改动|仅告警 H2 隔离环境，未连真实业务库；当前未提交的 V57 迁移文件尚未在真实 MySQL 执行验证。测试通过不替代真机、迁移和外部渠道验收|
|Android / iOS|**未验证**|待验证小屏与横屏、原生键盘、读屏、授权拒绝、AI 录音与音频互斥、切档、系统打断、慢中快三档实际时长、真机触摸高亮与长表单。真实微信通知与短信不在本轮验收范围|

后续真机建议用同一合成账号和虚构档案，对比两种布局的档案、计划、剂次、记录、药盒与预警 ID，验证拒绝授权及退出后的数据边界；同时验证 AI 返回键四种入口路径、消息删除后待办仍可从家庭照护进入、公告中心本机已读与详情下架处理。以固定试听音频分别计时，检查取消、切页和锁屏恢复均不会误播，记录机型、系统版本、基础库、音源格式和结果。

### 7.4 关怀模式交付文件清单

以下列出当前关怀模式主要涉及路径，替代上一版按 WAV 文件逐个列出的旧清单。完整的文件增删以 Git 差异为准。

<details>
<summary>新增小程序文件与自动化测试（当前重点路径）</summary>

- `miniprogram/assets/care/`：8 个 SVG（`ask.svg`、`family.svg`、`manage.svg`、`news.svg`、`today.svg`、`scroll-seen.svg`、`scroll-top.svg`、`speaker.svg`）与 18 条 MP3（`accepted`、`ask`、`family`、`manage`、`news`、`sample`、`saved`、`today`、`page-ask`、`page-exit`、`page-family`、`page-features`、`page-manage`、`page-more`、`page-news`、`page-note`、`page-settings`、`page-today`）
- `miniprogram/components/care-bar/index.js`、`index.json`、`index.wxml`、`index.wxss`
- `miniprogram/components/care-read-dock/index.js`、`index.json`、`index.wxml`、`index.wxss`
- `miniprogram/pages/announcements/announcements.js`、`announcements.json`、`announcements.wxml`、`announcements.wxss`
- `miniprogram/utils/care-mode.js`
- `miniprogram/utils/care-notices.js`
- `miniprogram/utils/care-speech.js`
- `miniprogram/utils/care-page-reading.js`
- `miniprogram/utils/care-page-speech.js`
- `miniprogram/utils/speech-focus.js`
- `miniprogram/utils/announcement-read.js`
- `miniprogram/utils/inbox-badges.js`
- `miniprogram/assets/notifications/announce.svg`、`brush.svg`、`gear.svg`
- `scripts/test-care-mode.cjs`
- `scripts/test-notifications-manage.cjs`
- `scripts/test-announcements-month.cjs`
- `scripts/test-plan-conflicts.cjs`
- `scripts/test-profile-identity.cjs`

</details>

<details>
<summary>修改已有小程序文件及进度报告</summary>

- `miniprogram/app.js`
- `miniprogram/app.json`
- `miniprogram/app.wxss`
- `miniprogram/components/ai-composer/index.js`
- `miniprogram/components/ai-composer/index.wxml`
- `miniprogram/components/ai-composer/index.wxss`
- `miniprogram/components/ai-composer/voice.js`
- `miniprogram/components/ai-float-ball/index.js`
- `miniprogram/components/ai-float-ball/index.wxml`
- `miniprogram/components/ai-float-ball/index.wxss`
- `miniprogram/components/ai-float-ball/playback.js`
- `miniprogram/components/plan-assistant/plan-assistant.js`
- `miniprogram/components/plan-assistant/plan-assistant.wxml`
- `miniprogram/components/plan-assistant/plan-assistant.wxss`
- `miniprogram/custom-tab-bar/index.js`
- `miniprogram/custom-tab-bar/index.wxml`
- `miniprogram/custom-tab-bar/index.wxss`
- `miniprogram/pages/ai/ai.js`
- `miniprogram/pages/ai/ai.wxml`
- `miniprogram/pages/ai/ai.wxss`
- `miniprogram/pages/announcement-detail/announcement-detail.js`
- `miniprogram/pages/announcement-detail/announcement-detail.wxml`
- `miniprogram/pages/calendar/calendar.js`
- `miniprogram/pages/calendar/calendar.wxml`
- `miniprogram/pages/channels/channels.js`
- `miniprogram/pages/channels/channels.wxml`
- `miniprogram/pages/family/family.js`
- `miniprogram/pages/family/family.wxml`
- `miniprogram/pages/home/home.js`
- `miniprogram/pages/home/home.wxml`
- `miniprogram/pages/home/home.wxss`
- `miniprogram/pages/notifications/notifications.js`
- `miniprogram/pages/notifications/notifications.wxml`
- `miniprogram/pages/plan-code/plan-code.js`
- `miniprogram/pages/plan-code/plan-code.wxml`
- `miniprogram/pages/plan-entry/plan-entry.js`
- `miniprogram/pages/plan-entry/plan-entry.wxml`
- `miniprogram/pages/plan-history/plan-history.js`
- `miniprogram/pages/plan-history/plan-history.wxml`
- `miniprogram/pages/plan-list/plan-list.js`
- `miniprogram/pages/plan-list/plan-list.wxml`
- `miniprogram/pages/plans/plans.js`
- `miniprogram/pages/plans/plans.wxml`
- `miniprogram/pages/profile-create/profile-create.js`
- `miniprogram/pages/profile-create/profile-create.wxml`
- `miniprogram/pages/profile-detail/profile-detail.js`
- `miniprogram/pages/profile-detail/profile-detail.wxml`
- `miniprogram/pages/profile-detail/profile-detail.wxss`
- `miniprogram/pages/profile-medicine-edit/profile-medicine-edit.js`
- `miniprogram/pages/profile-medicine-edit/profile-medicine-edit.wxml`
- `miniprogram/pages/profile/profile.js`
- `miniprogram/pages/profile/profile.wxml`
- `miniprogram/pages/profile/profile.wxss`
- `miniprogram/pages/profiles/profiles.js`
- `miniprogram/pages/profiles/profiles.wxml`
- `miniprogram/pages/real-name/real-name.js`
- `miniprogram/pages/real-name/real-name.wxml`
- `miniprogram/pages/records/records.js`
- `miniprogram/pages/records/records.wxml`
- `miniprogram/pages/reminder-detail/reminder-detail.js`
- `miniprogram/pages/reminder-detail/reminder-detail.wxml`
- `miniprogram/pages/reminder-settings/reminder-settings.js`
- `miniprogram/pages/reminder-settings/reminder-settings.wxml`
- `miniprogram/pages/reminder-settings/reminder-settings.wxss`
- `miniprogram/pages/reminders/reminders.js`
- `miniprogram/pages/reminders/reminders.wxml`
- `miniprogram/pages/reminders/reminders.wxss`
- `miniprogram/pages/statistics/statistics.js`
- `miniprogram/pages/statistics/statistics.wxml`
- `miniprogram/utils/ai-float-geometry.js`
- `miniprogram/utils/ai-float.js`
- `miniprogram/utils/reply-speech.js`
- `PROJECT_STATUS.md`

</details>

## 8. 风险清单、占位与近期改动

### 8.1 按影响排序的复核事项

优先级是本次审查建议。P0 优先处理数据和授权风险，P1 影响业务正确性或答辩口径，P2 为体验、维护与范围问题。下表未在真实账号上执行破坏性验证，也不声称发生过数据丢失或越权。

|级别|现象与证据|可能影响|建议的最小核验|
|---|---|---|---|
|P0|当前工作区有 29 个已跟踪修改和 4 个未跟踪路径（共 9 个新文件），其中 `database/migrations/V57__notification_visibility.sql` 给 `user_notifications` 增加 `deleted_at` 与索引，而 `NotificationRepository` 所有查询已直接引用该列；V57 未跟踪、也未被本次审查执行到真实库。新旧代码与迁移必须一起部署|若只更新后端未执行 V57，消息列表、未读数、标记已读/未读、删除与业务通知查询会因缺列报错；只导出已跟踪提交会漏掉公告中心页、通知图标、`inbox-badges.js` 和 V57，造成前后端/库不一致|在隔离 MySQL 副本从 V56 升级到 V57 并验证存量数据、回滚和索引；以空白库完整跑 V1–V57；打包时纳入全部未跟踪文件并同时部署前端/后端，核对 `/notifications`、`read`、`unread`、`delete`、`read-all` 与公告中心|
|P1|家庭照护界面已按角色收敛：被照护人账号不生成或渲染功能授权开关，照护人账号显示 8 项 self-edit 例外；`FamilyService.planGrant` 继续禁止照护人自授权（403 `SELF_GRANT_FORBIDDEN`）。本次完成源码与 Node 角色回归，但微信开发者工具和真机两视角尚未复验|若仍运行旧小程序包，界面可能继续显示旧开关；前端隐藏也不等于撤销既有授权，不能据此判断数据库权限已改变|重新编译并预览最新小程序，分别用照护人和被照护人合成账号核对关系卡；需要改变既有权限时走相应后端授权流程，不能只靠隐藏界面|
|P1|账号注销：`AuthController` 已提供 `/me/account-closure` 与 `/me/close-account`，`AccountDeletionService` 已在预检和事务内校验有效照护关系与共享数据阻断并保护已交接档案；但小程序 `profile` 页没有注销入口，也没有展示未解除关系及解除入口|用户无法从小程序完成账号注销，无法在界面查看阻断原因；旧任务“小程序授权与注销界面”仍未完成。后端默认安全拒绝，但不能据此宣称用户端注销功能已完成|在合成账号上验证有/无照护关系、创建人被交接、曾维护公共数据及多段关系场景；补 UI 预检、列关系和解除入口、二次确认与错误展示，并检查管理员关停和启动清理跳过逻辑|
|P1|`StatisticsService:62、121` 依赖查看提醒，`ProfileMedicineService:41` 按档案可达读取；`MedicationProfileService:488–493` 并非所有字段均受 full 保护|无查看服药记录权限者可能仍见汇总、药品资料、性别和身高等字段。是否应允许需明确|用只读档案、仅看提醒、不看记录、已撤销四种身份对比 API 及 CSV、AI 引用字段|
|P1|`statistics.wxml:37` 标为按时服药率，`StatisticsService:226–246` 实际为已完成 ÷（已完成 + 漏服），用量为计划剂量乘完成次数|迟到、补录、部分服用与严格准时率或实际扣减不一致。页面写有公式，但标题与开题“按时”有差距|先定义准时窗口、延后基准及分母。用按时、迟到、部分、补录、跳过、取消和跨月分别验证页面与 CSV，未定义前按完成率讲解|
|P1|计划冲突检查覆盖范围有限：`PlanConflictService.existingSlots` 只取 ACTIVE、非 care_pending、未删除且未过期的计划；`resumePlan` 与 `enablePlan` 未再次调用 `requireNoOverlap`，暂停/停用计划恢复时可能与新计划重叠。相互作用匹配依赖 `medicine_interactions` 有效条目和名称包含匹配，知识库缺条目不会提示|暂停同药计划后另建重叠计划，再恢复旧计划可能绕过硬冲突阻断；不同药换药衔接仅在知识库命中时提醒。属于静态覆盖缺口，未证明发生实际漏拦|在隔离库复现“暂停—新建重叠—恢复”、停用后启用、不同药知识库命中/未命中、同名不同规格、跨日首尾相接和修改周期等场景，视结果决定恢复前是否强制预检|
|P1|`AuthController:112` 退出方法为空；`M/app.js:29、63` 另有 5 分钟后台锁|主动退出本机不等于服务端按会话吊销。后台时间达到阈值会再次展示登录|区分账户改密使旧会话失效、本机退出与单会话撤销。用隔离账号确认服务端会话策略、进后台和刷新|
|P1|`ai-float-ball/index.js:138、417`、`AiSpeechClient:50–76`、`plan-assistant.js:773、805`|有档案时默认问答可使用授权摘要，转写音频在提取同意之前就可能发往识别提供方|用虚构输入核对页面帮助、档案问答、转写及提取四条请求的字段和提示时点。禁止用真实病史做日志样本|
|P1|`CryptoService:52–68、100–101、138–140` 有开发回退和旧密钥读取兼容，DemoModeGuard 的生产条件不能替代密钥验收|本机有配置项不证明运行进程采用或既有数据已全部重加密。仅轮换密钥可能破坏查找和解密|先在离线副本验证备份恢复、旧密文读、新写、手机号索引和关闭兼容后的可读性，检查生产缺密钥应失败|
|P2|公告阅读状态由 `M/utils/announcement-read.js` 按账号存本机，不写服务端；`announcement-detail` 重新请求整个已发布公告列表匹配 ID；消息中心、公告中心与公告详情都有未读/跳转状态|换设备或清缓存后公告重新显示未读，多端状态不一致；公告量大时详情重复拉全文|明确是否需要服务端公告阅读表。弱网和下架场景验证公告详情；公告量增大后再考虑单条已发布查询|
|P2|完整 `authorizations`、`plan-permissions`、`self-edit` 接口和旧邀请通道并存；被照护人账号已不提供功能授权开关，照护人账号仅提供 self-edit 例外；`AiConversationService:418–421` 保留无页面的旧跳转；`ReminderService:843` 仍有医生改版提示|后端接口与当前界面范围不同，旧路由和文案仍可能误导演示；旧测试文件名不代表已删除组件仍上线|逐项核验引用再清理。普通微信登录、独立医生审核均不作为当前演示入口；保持照护授权说明、接口用途与返回文案一致|
|P2|设置本机存储范围及主动退出清空行为不同，散装短期时长、统一剂量换算规则未明确；本机提交尚未证明推送 GitHub|用户可能感到偏好丢失；不能宣称任意单位都自动扣减；换机可能缺少最新提交|明确偏好是否跨登录、跨设备及短期定义。用不可换算单位检查提示和库存保护；核对远端分支与提交后再答辩|

### 8.2 近期变更与运行条件

- 相对上一版报告基线 `1b1b534`，后续本地提交依次为：`09f0d93`（完善关怀模式、消息中心、照护权限与后台管理，新增 V56）、`41f77e8`（关怀提示音 WAV 改 MP3）、`9fc4657`（区分无账号代管与家人账号授权档案）、`601c82c`（提醒页功能宫格删去「切换用药档案」并改为 6 项 3×2）、`5d8574e`（曾加录入助手返回，后被 `98c1006` 替代）、`98c1006`（AI 自定义导航栏返回键并按提醒入口显隐）、`f4a08f7`（照护计划操作与用药冲突预检）、`ab9a79e`（首页两卡间距）。审查时 HEAD 为 `ab9a79e`，工作区另有 29 个已跟踪修改与 4 个未跟踪路径（`PROJECT_STATUS.md` 自身本次更新不计入该统计）。
- 当前未提交改动集中在：`V57__notification_visibility.sql` 软删除字段与索引；个人消息列表/未读/批量读写/删除排除已删除行；`POST /notifications/delete` 与 `GET /plan-invitations/pending`；公告查询增加已到发布时间过滤；新增公告中心页与 3 个通知 SVG；消息中心管理/删除/回顶与公告中心拆分；首页/我的/家庭/计划列表文案与角标同步；家庭照护待接收计划区；`care-page-reading` 适配公告与待接收计划。相关后端测试和测试 schema 已同步更新，脚本测试已更新；当前工作区未提交也未证明已推送远端。
- 运行与部署条件仍需合并检查 `launcher.env.example`、`scripts/start.ps1`、`backend/src/main/resources/application.yml`；本地忽略文件中有加密和 AI 相关配置键，本报告不记录值。默认简单缓存，Redis 需确认 CACHE_TYPE、REDIS_HOST、REDIS_PORT、REDIS_HEALTH_ENABLED 及实际命中和失效。Redis 运行未验证。
- 真实短信、实名和微信需要分别部署提供方，核对 SMS_PROVIDER、网关签名或模板、实名提供方、小程序平台身份、订阅模板和用户授权次数。DemoModeGuard 有生产启动限制。还需检查小程序请求、上传、下载合法域名、HTTPS、流代理缓冲、隐私声明和真机授权。模拟提供方和测试桩不证明送达。
- 模型与音频要分别核对 AI_PROVIDER、文本和视觉模型、转写服务、AI_LOCAL_TTS_EXECUTABLE、转码程序及普通话语音资源。应用启动还会触发 Flyway、Quartz 和历史注销清理，这也是本次不启动服务核验的原因。本次 Node 脚本运行未修改数据库；后端离线测试只使用 H2 隔离环境。

## 9. 测试证据与毕业设计验收建议（2026-12-29 核验）

### 9.1 实际结果

本次审查运行了只读的小程序静态脚本、Node 脚本测试和管理后台 Node 测试；核对并统计了 11:17–11:18 刚生成的后端 Surefire XML 和历史构建日志。未连接真实业务库、未执行迁移、未启动服务、未重新执行 Vite 构建、未做微信开发者工具或真机验收。时间均为项目所在主机 2026-12-29 本地时间。历史测试只说明当次环境的结果，不能写成当前所有工作区均重跑通过。

|检查|证据|结果|限制|
|---|---|---|---|
|后端同批套件|`backend/target/surefire-reports/TEST-*.xml`，2026-12-29 11:17–11:18 生成的 45 个类（排除更早 00:41 的 CareFlowProbeTests）|45 类、328 项、326 通过、0 失败、0 错误、2 跳过|跳过项为 `AiStreamReaderTest` 与 `UserDataIsolationTests` 各 1 项（缺 `TEST_MP3`）。报告生成后无后端源码变更；运行于 H2 隔离 schema，不代表真实 MySQL 迁移或外部渠道。后端测试包含当时工作区未提交修改|
|小程序静态检查|本次只读运行 `node .tmp/check-miniprogram.js`|STATIC CHECK OK，退出码 0|检查标签配对、声明式事件方法、JSON、页面和组件文件完整性。不是微信编译器或真机验证|
|小程序脚本测试|本次只读运行 `node --test scripts/test-*.cjs`|25 个脚本文件、199 项通过、0 失败、0 跳过|包含消息中心、公告生效、计划冲突、关怀模式、AI 返回/档案身份等模拟用例；不代表原生触摸、录音、网络和音频均正常|
|管理后台测试|本次只读运行 `frontend/tests/*.test.mjs`|41 项中 9 通过、0 失败、32 跳过|跳过主要关联已下线 Web 用户端，不能说 41 项全部通过。后台前端本次无源码改动；管理员视觉与真实操作仍需补测|
|后台构建|`.tmp/finish-build.log`（2026-12-28 08:48）|历史 Vite 构建成功记录，耗时 2.76 秒|本次未重跑 `vite build`，不证明生产资源路径、反向代理或登录可用|
|微信开发者工具、真机和外部服务|本次无现场验收|**未验证**|包括最新公告中心页编译、微信预览、上传、iOS / Android、长连接、后台唤醒、真实推送、麦克风和媒体权限、文件分享、Redis、模型及语音质量。V57 迁移也未在真实库执行验证|

### 9.2 建议按以下顺序收尾

1. **先守住交付与升级。** 在隔离 MySQL 副本验证 V56 → V57 升级（`deleted_at` 与索引）、旧消息兼容、回滚和 V1 至 V57 全量新建；同时把当前未提交的消息/公告改动、V57 和新增页面纳入版本管理并确认远端分支。验证 `/notifications` 列表、未读、已读/未读、批量删除及删除后 `/plan-invitations/pending` 与家庭照护待办仍可进入。
2. **复验 UI 与权限一致性。** 用合成账号在微信开发者工具和真机核对：被照护人账号无功能授权开关，照护人账号可设置 self-edit 例外，照护人自授权仍被服务端拒绝，多照护人全部授权与撤销规则不变；另补注销预检/未解除关系展示/解除入口。核对档案 ID、计划 ID、权限行、任务数与事实记录，禁止用姓名比对或操作现有用户资料。
3. **验证计划与指标。** 复现同药时段重叠、跨周期不足 24 小时、不同药同周期及换药衔接且知识库命中/未命中、暂停后新建再恢复、编辑/修改周期/停止提醒/永久停止；随后用同档同药双计划、不同到期日、迟到、部分服用、跨月和未来生效数据核对确认与撤销、连续两次家属漏服预警、未授权者不可见、CSV 与页面数值及旧计划历史不变。
4. **最后做真实端体验收。** 在确认可用的微信开发者工具与真机分别验证 26 页（含公告中心）和 AI 自定义导航返回键四种入口、首页两卡间距、消息中心批量操作与双态回顶、公告下架/本机已读、家庭接收直达、关怀整页朗读与 MP3/WAV 混播、录音拒绝、流中断、悬浮层不挡操作、静音、退后台和账号切换。每个结果标明设备、环境、时间、角色、预期与实际；现场若只能演示站内消息，明确外部渠道未验证。

## 附录 A　业务接口索引

按 `J/controller/` 的映射注解逐条提取，L 为该 Java 文件注解行号。下表列出完整 `/api/v1` 路径，包括历史接口。仅计项目显式声明的 HTTP 方法，不计框架自动路由、OpenAPI、Actuator 和静态文件。映射存在不代表小程序有对应按钮。

|控制器文件|行号|方法|路径|
|---|---:|---|---|
|`AdminController.java`|45|GET|`/api/v1/admin/alarms`|
|`AdminController.java`|57|POST|`/api/v1/admin/alarms/{id}/actions`|
|`AdminController.java`|73|GET|`/api/v1/admin/users`|
|`AdminController.java`|84|POST|`/api/v1/admin/users/{id}/reset-password`|
|`AdminController.java`|97|POST|`/api/v1/admin/users/{id}/reset-request/dismiss`|
|`AdminController.java`|105|POST|`/api/v1/admin/users/test`|
|`AdminController.java`|112|POST|`/api/v1/admin/users/{id}/test-password`|
|`AdminController.java`|119|POST|`/api/v1/admin/users/{id}/close-account`|
|`AdminController.java`|125|POST|`/api/v1/admin/users/{id}/ban`|
|`AdminController.java`|128|POST|`/api/v1/admin/users/{id}/unban`|
|`AdminController.java`|137|POST|`/api/v1/admin/users/closed/purge`|
|`AdminController.java`|146|GET|`/api/v1/admin/deliveries`|
|`AdminController.java`|156|GET|`/api/v1/admin/audit-logs`|
|`AdminController.java`|168|GET|`/api/v1/admin/medicines`|
|`AdminController.java`|174|POST|`/api/v1/admin/medicines`|
|`AdminController.java`|181|PUT|`/api/v1/admin/medicines/{id}`|
|`AdminController.java`|189|POST|`/api/v1/admin/medicines/{id}/status`|
|`AdminController.java`|198|GET|`/api/v1/admin/medicine-categories`|
|`AdminController.java`|204|POST|`/api/v1/admin/medicine-categories`|
|`AdminController.java`|212|GET|`/api/v1/admin/medicine-interactions`|
|`AdminController.java`|217|POST|`/api/v1/admin/medicine-interactions`|
|`AdminController.java`|224|PUT|`/api/v1/admin/medicine-interactions/{id}`|
|`AdminController.java`|231|POST|`/api/v1/admin/medicine-interactions/{id}/status`|
|`AdminController.java`|240|GET|`/api/v1/admin/announcements`|
|`AdminController.java`|245|POST|`/api/v1/admin/announcements`|
|`AdminController.java`|253|POST|`/api/v1/admin/announcements/{id}/offline`|
|`AdminController.java`|262|GET|`/api/v1/admin/ai-conversations`|
|`AdminController.java`|270|GET|`/api/v1/admin/ai-conversations/{id}/messages`|
|`AdminController.java`|275|POST|`/api/v1/admin/ai-conversations/{id}/review`|
|`AdminController.java`|282|DELETE|`/api/v1/admin/ai-conversations/{id}`|
|`AdminController.java`|288|GET|`/api/v1/admin/medicines/{medicineId}/leaflets`|
|`AdminController.java`|293|POST|`/api/v1/admin/medicines/{medicineId}/leaflets`|
|`AdminController.java`|300|PUT|`/api/v1/admin/leaflets/{id}`|
|`AdminController.java`|306|POST|`/api/v1/admin/leaflets/{id}/status`|
|`AiController.java`|30|POST|`/api/v1/ai/ask`|
|`AiController.java`|36|POST|`/api/v1/ai/ask/page`|
|`AiController.java`|47|POST|`/api/v1/ai/images`|
|`AiController.java`|54|GET|`/api/v1/ai/images/{id}`|
|`AiController.java`|70|POST|`/api/v1/ai/transcriptions`|
|`AiController.java`|76|GET|`/api/v1/ai/conversations`|
|`AiController.java`|82|GET|`/api/v1/ai/conversations/{id}`|
|`AiController.java`|94|POST|`/api/v1/ai/conversations/delete`|
|`AiController.java`|101|POST|`/api/v1/ai/conversations/{id}/rename`|
|`AiController.java`|109|POST|`/api/v1/ai/conversations/{id}/pin`|
|`AiController.java`|116|POST|`/api/v1/ai/suggestions/{id}/apply`|
|`AiReplySpeechController.java`|28|POST|`/api/v1/ai/reply-speech/mp3`|
|`AiReplySpeechController.java`|35|GET|`/api/v1/ai/reply-speech/{id}.mp3`|
|`AiReplySpeechController.java`|43|POST|`/api/v1/ai/reply-speech`|
|`AiStreamController.java`|33|POST|`/api/v1/ai/ask/page/stream`|
|`AiStreamController.java`|40|POST|`/api/v1/ai/ask/stream`|
|`AnnouncementController.java`|20|GET|`/api/v1/announcements`|
|`AuthController.java`|26|POST|`/api/v1/auth/admin/login`|
|`AuthController.java`|28|POST|`/api/v1/auth/login/phone/password`|
|`AuthController.java`|41|POST|`/api/v1/auth/sms/send`|
|`AuthController.java`|47|POST|`/api/v1/auth/login/phone`|
|`AuthController.java`|53|POST|`/api/v1/auth/register/phone`|
|`AuthController.java`|62|POST|`/api/v1/auth/wechat/login`|
|`AuthController.java`|68|POST|`/api/v1/auth/wechat/bind-phone`|
|`AuthController.java`|73|POST|`/api/v1/me/wechat/bind/code`|
|`AuthController.java`|78|POST|`/api/v1/me/wechat/bind`|
|`AuthController.java`|87|POST|`/api/v1/me/wechat/unbind/code`|
|`AuthController.java`|93|POST|`/api/v1/me/wechat/unbind`|
|`AuthController.java`|100|GET|`/api/v1/me/real-name`|
|`AuthController.java`|106|POST|`/api/v1/me/real-name`|
|`AuthController.java`|112|POST|`/api/v1/auth/logout`|
|`AuthController.java`|113|GET|`/api/v1/me`|
|`AuthController.java`|115|GET|`/api/v1/me/account-closure`|
|`AuthController.java`|120|POST|`/api/v1/me/close-account`|
|`AuthController.java`|134|POST|`/api/v1/auth/password-reset-requests`|
|`AuthController.java`|146|PUT|`/api/v1/me/profile`|
|`AuthController.java`|162|POST|`/api/v1/me/avatar`|
|`AuthController.java`|168|PUT|`/api/v1/me/avatar`|
|`AuthController.java`|175|POST|`/api/v1/me/password`|
|`AuthController.java`|186|POST|`/api/v1/me/password/code`|
|`AuthController.java`|192|POST|`/api/v1/me/password/set`|
|`AuthController.java`|207|POST|`/api/v1/me/current-profile`|
|`AuthController.java`|213|GET|`/api/v1/health`|
|`AvatarController.java`|36|GET|`/api/v1/avatars/{fileName}`|
|`FamilyController.java`|29|GET|`/api/v1/family/relations`|
|`FamilyController.java`|35|GET|`/api/v1/family/invitations`|
|`FamilyController.java`|43|POST|`/api/v1/family/invitations`|
|`FamilyController.java`|56|POST|`/api/v1/family/invitations/claim`|
|`FamilyController.java`|63|POST|`/api/v1/family/invitations/{id}/accept`|
|`FamilyController.java`|76|DELETE|`/api/v1/family/invitations/{id}`|
|`FamilyController.java`|82|PUT|`/api/v1/family/relations/{relationId}/plan-permissions/{code}`|
|`FamilyController.java`|89|PUT|`/api/v1/family/relations/{relationId}/self-edit-permissions/{code}`|
|`FamilyController.java`|95|PUT|`/api/v1/family/relations/{relationId}/authorizations`|
|`FamilyController.java`|103|DELETE|`/api/v1/family/relations/{relationId}`|
|`FamilyController.java`|116|GET|`/api/v1/family/care-requests`|
|`FamilyController.java`|123|GET|`/api/v1/family/care-requests/eligibility`|
|`FamilyController.java`|129|POST|`/api/v1/family/care-requests`|
|`FamilyController.java`|135|GET|`/api/v1/family/transferable-plans`|
|`FamilyController.java`|140|POST|`/api/v1/family/care-requests/{id}/plans`|
|`FamilyController.java`|147|GET|`/api/v1/family/care-requests/by-code/{code}`|
|`FamilyController.java`|154|POST|`/api/v1/family/care-requests/{id}/approve`|
|`FamilyController.java`|161|POST|`/api/v1/family/care-requests/{id}/reject`|
|`FamilyController.java`|168|DELETE|`/api/v1/family/care-requests/{id}`|
|`MedicationProfileController.java`|34|GET|`/api/v1/medication-profiles`|
|`MedicationProfileController.java`|39|POST|`/api/v1/medication-profiles`|
|`MedicationProfileController.java`|45|GET|`/api/v1/medication-profiles/drafts`|
|`MedicationProfileController.java`|50|GET|`/api/v1/medication-profiles/drafts/{id}`|
|`MedicationProfileController.java`|55|POST|`/api/v1/medication-profiles/drafts`|
|`MedicationProfileController.java`|61|PUT|`/api/v1/medication-profiles/drafts/{id}`|
|`MedicationProfileController.java`|67|PUT|`/api/v1/medication-profiles/{id}`|
|`MedicationProfileController.java`|78|DELETE|`/api/v1/medication-profiles/{id}`|
|`MedicationRecordController.java`|32|GET|`/api/v1/medication-records`|
|`MedicineController.java`|31|GET|`/api/v1/medicines`|
|`MedicineController.java`|41|GET|`/api/v1/medicines/interactions`|
|`MedicineController.java`|49|GET|`/api/v1/medicines/{id}/interactions`|
|`MedicineController.java`|58|GET|`/api/v1/medicines/barcode/{code}`|
|`MedicineController.java`|63|GET|`/api/v1/medicines/{id}`|
|`NotificationController.java`|26|GET|`/api/v1/notifications`|
|`NotificationController.java`|31|POST|`/api/v1/notifications/{id}/read`|
|`NotificationController.java`|37|POST|`/api/v1/notifications/read`|
|`NotificationController.java`|43|POST|`/api/v1/notifications/unread`|
|`NotificationController.java`|49|POST|`/api/v1/notifications/delete`|
|`NotificationController.java`|55|POST|`/api/v1/notifications/read-all`|
|`PhonePasswordResetController.java`|20|POST|`/api/v1/auth/password-reset/code`|
|`PhonePasswordResetController.java`|25|POST|`/api/v1/auth/password-reset/verify`|
|`PhonePasswordResetController.java`|30|POST|`/api/v1/auth/password-reset/complete`|
|`PlanConflictController.java`|24|POST|`/api/v1/reminders/plan-conflicts/check`|
|`PlanHistoryController.java`|18|GET|`/api/v1/reminders/plan-history`|
|`PlanHistoryController.java`|29|GET|`/api/v1/reminders/plan-history/{id}`|
|`PlanImportController.java`|18|POST|`/api/v1/plan-imports/extract`|
|`PlanImportController.java`|25|POST|`/api/v1/plan-imports/manual`|
|`PlanImportController.java`|28|POST|`/api/v1/plan-imports/extract-text`|
|`PlanImportController.java`|32|POST|`/api/v1/plan-imports/{id}/confirm`|
|`PlanImportController.java`|35|PUT|`/api/v1/plan-imports/{id}`|
|`PlanImportController.java`|38|GET|`/api/v1/plan-imports`|
|`PlanImportController.java`|41|GET|`/api/v1/plan-imports/{id}`|
|`PlanImportController.java`|44|DELETE|`/api/v1/plan-imports/{id}`|
|`PlanImportController.java`|46|GET|`/api/v1/plan-sources/{id}/image`|
|`PlanImportController.java`|51|POST|`/api/v1/reminders/plans/{id}/revision`|
|`PlanImportController.java`|54|POST|`/api/v1/reminders/plans/{id}/stop`|
|`PlanImportController.java`|57|POST|`/api/v1/reminders/plans/{id}/withdraw`|
|`PlanImportController.java`|60|GET|`/api/v1/plan-codes`|
|`PlanImportController.java`|62|GET|`/api/v1/plan-invitations/pending`|
|`PlanImportController.java`|67|GET|`/api/v1/plan-invitations/{code}`|
|`PlanImportController.java`|69|POST|`/api/v1/plan-invitations/{code}/reject`|
|`PlanImportController.java`|71|POST|`/api/v1/plan-invitations/{id}/withdraw`|
|`PlanImportController.java`|73|POST|`/api/v1/plan-invitations/{code}/accept`|
|`PlanImportController.java`|75|GET|`/api/v1/plans/{id}/origin`|
|`ProfileMedicineController.java`|30|GET|`/api/v1/medication-profiles/{profileId}/medicines`|
|`ProfileMedicineController.java`|36|GET|`/api/v1/medication-profiles/{profileId}/medicines/{id}`|
|`ProfileMedicineController.java`|43|POST|`/api/v1/medication-profiles/{profileId}/medicines`|
|`ProfileMedicineController.java`|51|PUT|`/api/v1/medication-profiles/{profileId}/medicines/{id}`|
|`ProfileMedicineController.java`|60|DELETE|`/api/v1/medication-profiles/{profileId}/medicines/{id}`|
|`ReminderChannelController.java`|27|POST|`/api/v1/reminder-channels/wechat`|
|`ReminderChannelController.java`|30|DELETE|`/api/v1/reminder-channels/wechat`|
|`ReminderChannelController.java`|37|GET|`/api/v1/reminder-channels`|
|`ReminderChannelController.java`|38|GET|`/api/v1/reminder-channels/preferences`|
|`ReminderChannelController.java`|39|PUT|`/api/v1/reminder-channels/preferences`|
|`ReminderChannelController.java`|44|POST|`/api/v1/reminder-channels/phone-code`|
|`ReminderChannelController.java`|45|POST|`/api/v1/reminder-channels/verify-phone`|
|`ReminderChannelController.java`|46|PUT|`/api/v1/reminder-channels/sms`|
|`ReminderChannelController.java`|47|GET|`/api/v1/reminder-channels/deliveries`|
|`ReminderChannelController.java`|48|GET|`/api/v1/reminder-channels/calendar`|
|`ReminderController.java`|33|GET|`/api/v1/reminders`|
|`ReminderController.java`|47|POST|`/api/v1/reminders/otc`|
|`ReminderController.java`|57|POST|`/api/v1/reminders/{id}/actions`|
|`ReminderController.java`|64|PUT|`/api/v1/reminders/{id}/intake`|
|`ReminderController.java`|70|GET|`/api/v1/reminders/plans/{id}/inventory`|
|`ReminderController.java`|76|PUT|`/api/v1/reminders/plans/{id}/inventory`|
|`ReminderController.java`|83|POST|`/api/v1/reminders/plans/{id}/stock`|
|`ReminderController.java`|93|POST|`/api/v1/reminders/{id}/postpone/cancel`|
|`ReminderController.java`|101|PUT|`/api/v1/reminders/{id}`|
|`ReminderController.java`|108|PUT|`/api/v1/reminders/plans/{planId}`|
|`ReminderController.java`|118|PUT|`/api/v1/reminders/plans/{planId}/cycle`|
|`ReminderController.java`|135|GET|`/api/v1/reminders/calendar`|
|`ReminderController.java`|149|GET|`/api/v1/reminders/{id}`|
|`ReminderController.java`|155|PUT|`/api/v1/reminders/plans/{planId}/medicine`|
|`ReminderController.java`|165|POST|`/api/v1/reminders/plans/{planId}/pause`|
|`ReminderController.java`|174|POST|`/api/v1/reminders/plans/{planId}/resume`|
|`ReminderController.java`|184|POST|`/api/v1/reminders/plans/{planId}/enable`|
|`ReminderController.java`|194|POST|`/api/v1/reminders/plans/{planId}/stop-reminder`|
|`ReminderController.java`|204|DELETE|`/api/v1/reminders/plans/{planId}`|
|`StatisticsController.java`|35|GET|`/api/v1/statistics`|
|`StatisticsController.java`|45|GET|`/api/v1/statistics/expiring`|
|`StatisticsController.java`|52|GET|`/api/v1/statistics/export`|

## 附录 B　测试定位索引

### B.1 后端同批 Surefire 报告

文件相对于 `T/`。通过数按总数扣除失败、错误和跳过计算。各类关联能力见正文，套件通过不意味着覆盖每个业务分支。

|测试源文件|总数|通过|失败|错误|跳过|
|---|---:|---:|---:|---:|---:|
|`AccountProfileUpdateTests.java`|2|2|0|0|0|
|`AdminAiReviewTests.java`|2|2|0|0|0|
|`AdminAnnouncementTests.java`|3|3|0|0|0|
|`AdminAuthorizationTests.java`|3|3|0|0|0|
|`AdminCatalogTests.java`|4|4|0|0|0|
|`AdminDeliveryTests.java`|5|5|0|0|0|
|`AdminLeafletTests.java`|3|3|0|0|0|
|`AdminUserManagementTests.java`|7|7|0|0|0|
|`ai/AiConversationServiceTest.java`|5|5|0|0|0|
|`ai/AiStreamReaderTest.java`|3|2|0|0|1|
|`ai/PlanExtractionClientTests.java`|3|3|0|0|0|
|`AiImageInputTests.java`|3|3|0|0|0|
|`AvatarFlowTests.java`|3|3|0|0|0|
|`CarePermissionAndAccountClosureTests.java`|7|7|0|0|0|
|`CareRequestPlanShareTests.java`|31|31|0|0|0|
|`CrossWeekReplayTests.java`|2|2|0|0|0|
|`DoctorApplicationTests.java`|2|2|0|0|0|
|`LowStockAlertTests.java`|15|15|0|0|0|
|`MedicineAdminAuthorizationTests.java`|3|3|0|0|0|
|`MedremindApplicationTests.java`|1|1|0|0|0|
|`MiniprogramAuthTests.java`|21|21|0|0|0|
|`MissedDoseAutoRecordTests.java`|12|12|0|0|0|
|`NotificationManageTests.java`|5|5|0|0|0|
|`PasswordLoginThrottleTests.java`|4|4|0|0|0|
|`PasswordSessionTests.java`|5|5|0|0|0|
|`PlanConflictCheckTests.java`|6|6|0|0|0|
|`PlanDraftAndPauseTests.java`|10|10|0|0|0|
|`PlanWorkflowTests.java`|23|23|0|0|0|
|`ProfileCreateTests.java`|11|11|0|0|0|
|`ProfileDeleteTests.java`|5|5|0|0|0|
|`ProfileUpdateTests.java`|13|13|0|0|0|
|`ReminderDetailTests.java`|8|8|0|0|0|
|`ReminderDispatchTests.java`|16|16|0|0|0|
|`RollingScheduleTests.java`|4|4|0|0|0|
|`SensitiveFieldEncryptionTests.java`|5|5|0|0|0|
|`service/AuthServiceTest.java`|9|9|0|0|0|
|`service/CryptoServiceTest.java`|8|8|0|0|0|
|`service/DemoModeGuardTest.java`|6|6|0|0|0|
|`service/IdCardValidatorTest.java`|7|7|0|0|0|
|`service/PasswordAttemptLimiterTests.java`|5|5|0|0|0|
|`service/ReminderCalendarStatusTests.java`|7|7|0|0|0|
|`service/ReminderConfirmWindowTests.java`|8|8|0|0|0|
|`service/SmsCodeServiceDemoPhoneTest.java`|2|2|0|0|0|
|`service/StatisticsServiceTest.java`|8|8|0|0|0|
|`UserDataIsolationTests.java`|13|12|0|0|1|
|合计|328|326|0|0|2|

### B.2 小程序脚本

- `scripts/test-ai-composer-ui.cjs`
- `scripts/test-ai-float.cjs`
- `scripts/test-ai-header-paragraph.cjs`
- `scripts/test-ai-profiles.cjs`
- `scripts/test-ai-widget.cjs`
- `scripts/test-announcements-month.cjs`
- `scripts/test-care-handoff.cjs`
- `scripts/test-care-mode.cjs`
- `scripts/test-care-reminder-fixes.cjs`
- `scripts/test-care-reminders.cjs`
- `scripts/test-family-care-roles.cjs`
- `scripts/test-login-navigation.cjs`
- `scripts/test-notifications-manage.cjs`
- `scripts/test-plan-assistant-draft.cjs`
- `scripts/test-plan-assistant-form.cjs`
- `scripts/test-plan-conflicts.cjs`
- `scripts/test-plan-list-entry.cjs`
- `scripts/test-plan-stock.cjs`
- `scripts/test-profile-create.cjs`
- `scripts/test-profile-identity.cjs`
- `scripts/test-published-management.cjs`
- `scripts/test-reply-speech.cjs`
- `scripts/test-session-restore.cjs`
- `scripts/test-settings-save.cjs`
- `scripts/test-wechat-account-link.cjs`

### B.3 管理后台与遗留 Web 测试

- `frontend/tests/ai-floating.test.mjs`
- `frontend/tests/isolation.test.mjs`
- `frontend/tests/keyboard-viewport.test.mjs`
- `frontend/tests/leaflets.test.mjs`
- `frontend/tests/quick-assistant.test.mjs`
- `frontend/tests/session.test.mjs`
- `frontend/tests/speech-input.test.mjs`

# 家庭用药助手｜项目现状审查

生成时间 **2026-12-28 10:19:26+08:00**（项目所在 Windows 主机时间）。审查基线为 Git `1b1b534` 加生成时的工作区，包括未提交和未跟踪的源码。本文不记录本机用户名、服务地址、任何凭据、用户样本或实际用药数据。

> **关怀模式进度更新 · 2026-12-28**　已在现有小程序中接入，入口为「我的 → 设置 → 关怀模式」。新增客户端代码、样式、离线音频和测试，未新增业务接口或表。原审查时间、文件行号和历史测试数保留作基线，新增验证单独列在第 7 节。第 9 节描述的是更新前的审查，不是本轮的测试命令清单。

## 1. 结论与评估口径

项目已具备毕业设计的主体演示链路。普通用户通过原生微信小程序建档、录入和接收计划、确认服药、查记录与统计，照护人依据关系和权限参与。管理端可维护资料、公告及审核问答。**答辩前最优先核实的是交接后的档案归属和授权边界、统计指标是否准确，以及新库能否复现运行。** 站内任务、消息入库、网关受理和用户手机实际收到是四个不同结果。

|维度|本次可证明的范围|不能据此认定|
|---|---|---|
|源码|小程序 25 个页面、4 个底部标签；后台 16 条组件路由、15 个视图文件；19 个业务控制器，171 个 HTTP 方法与路径组合；迁移文件 V1 至 V55|运行实例已加载最新代码、所有路由都已端到端可用|
|已有测试|最近同批后端 42 类 310 项，308 通过、2 跳过；小程序本轮 21 组 170 项通过；Web 41 项中 9 通过、32 跳过；有构建成功记录|全部测试均执行、真实 MySQL 迁移成功、微信客户端或外部服务通过|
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
|★ 首页|`pages/home/home`|首个业务 Tab → 提醒、档案、记录、家庭、统计、消息中心、AI|问候、主要档案与家属入口、今日待服和下一次提醒，个人消息角标|
|★ 用药提醒|`pages/reminders/reminders`|底栏或接收回执 → 详情、日历、提醒方式、记录、计划管理、AI 录入|按档案切换，今日计数、待服药 / 已确认 / 漏服 / 全部、排序与快捷确认|
|提醒详情|`pages/reminder-detail/reminder-detail`|首页 / 提醒清单 / 消息链接传 id → 记录或消息中心|核对来源和周期，确认、补记、延后、跳过、漏服、纠错、撤销、加手机日历|
|服药记录|`pages/records/records`|首页 / 我的 / 档案或提醒详情传可选 profileId|按档案读取服药事实、时间和操作者，未指定时走后端默认档案|
|用药统计|`pages/statistics/statistics`|首页统计 / 档案有效期区域 → CSV|按月或自定义起止，计划、记录、消耗估算、临期提示|
|服药周期|`pages/calendar/calendar`|提醒快捷入口 / 计划列表 → 档案 / 指定计划|查看日历和剂次、计划状态，按权限调整时间、周期、药品、暂停或恢复|
|提醒方式|`pages/channels/channels`|提醒 → 提醒方式，带可选 profileId|订阅与次数、短信号码验证、渠道开关、投递记录和 ICS 导出|
|编辑计划|`pages/plans/plans`|计划详情传 profileId、planId → 返回列表|原计划变更表单，保存修订或送审。参数缺失回列表，原药分盒库存另在计划详情|
|我的用药计划|`pages/plan-list/plan-list`|档案查看和管理 / 录入助手 / 提醒 / 回执 → 编辑、家庭、日历、AI|按档案与状态分页；原卡展开详情，库存、生命周期、补充 / 替换、草稿入口|
|过往计划|`pages/plan-history/plan-history`|提醒 → 过往计划|按档案筛选、搜索与详情追溯，符合条件的暂停计划可恢复|
|核对用药计划|`pages/plan-code/plan-code`|消息链接传 code → 核对、拒绝或接收 → 回执|针对计划邀请，显示来源和变更，选择可用档案；与家庭申请的核对弹层分开|
|★ 智能问答|`pages/ai/ai`|底栏 / 其他页指定录入模式 → 问答或录入组件|问答档案、引用、图文和语音输入、历史会话、朗读；计划录入复用同一 Tab|
|计划录入助手|`pages/plan-entry/plan-entry`|其他页面悬浮窗的录入计划入口 → 本人 / 家人计划|独立宿主，复用 plan-assistant；已在 AI 页时可直接切内嵌模式|
|★ 我的|`pages/profile/profile`|底栏 → 档案、记录、消息、家庭、设置、实名|账号展示与资料编辑、首次设密或改密、退出登录，部分历史微信方法无界面入口|
|消息中心|`pages/notifications/notifications`|首页 / 我的 / 业务返回 → 公告详情、家庭申请、计划核对、提醒详情|公告与个人消息分区，单条及全部已读，按 link 分发|
|公告详情|`pages/announcement-detail/announcement-detail`|点公告卡片传 id → 原生返回消息中心|重新查询已发布列表，精确匹配 ID 显示标题、日期和全文，支持刷新、重试与下架提示|
|设置|`pages/reminder-settings/reminder-settings`|我的 → 设置，家庭页也可引导进入|漏服预警、稍后提醒、照护预警接收、悬浮球及自动播报开关|
|用药档案|`pages/profiles/profiles`|首页 / 我的 / 提醒 / 日历 → 新建、档案详情、发档案、药品、计划、统计|本人和家人档案切换、草稿恢复、健康资料、手动或扫码添加药品|
|新建用药档案|`pages/profile-create/profile-create`|档案添加 / 草稿 draftId / 家庭流程 → 返回|本人或家属建档，健康标签、自定义信息、联系人、保存草稿和正式创建|
|档案详情|`pages/profile-detail/profile-detail`|档案列表 / 接收回执传 id → 家庭、计划、记录、录入|查看和按字段编辑，发送档案、符合条件时删除。edit 参数可直接打开编辑|
|药品资料|`pages/profile-medicine-edit/profile-medicine-edit`|档案药品列表传 profileId 和可选 id → 返回|新增、编辑、删除档案药品，按条码辅助查目录。独立于计划库存|
|家庭与照护|`pages/family/family`|首页 / 我的 / 消息 / 发送档案与计划 → 回执或设置|发申请、附带计划、单独补发、接收、拒绝、撤回、关系授权与撤销|
|实名认证|`pages/real-name/real-name`|我的 → 实名认证 → 可回首页|填写、校验、提交、状态轮询或刷新，服务支持模拟与网关模式|

**容易混淆的入口**　计划详情是 `plan-list` 页面内展开区，计划编辑才跳 `plans`。档案详情和档案列表都能看个人信息。提醒详情是一次剂次，公告详情是公共信息。内嵌录入与独立录入只维护一套表单。非 Tab 页用 `navigateTo`，跨 Tab 定位由 `app.globalData` 携带意图后用 `switchTab`，返回时不应丢失原编辑内容。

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
|注销与账号清理|存在问题|用户端仅见退出及关闭编辑弹层；`/me/close-account`、后台关停和清理|AuthService:310、AccountDeletionService:46 起有真实删除路径。ClosedAccountCleanup 启动时遍历历史注销账号。跨档案归属风险见第 8 节|
|新建与编辑档案|已实现|profiles → profile-create / profile-detail，`/medication-profiles`|MedicationProfileService:258–317、318–442、530 起。姓名生成标题、本人型唯一、照护型关系和紧急联系人校验、真实日期、身高体重、健康标签与文本。紧急联系人保持联系字段。ProfileCreateTests、ProfileUpdateTests、test-profile-create|
|档案草稿、归档|已实现|创建页保存，列表继续填写，详情删除|MedicationProfileDraftService 按账号读写加密表单；创建时锁定、转正后移除。正式删除走 archive 并处理当前档案，区别于注销清库。ProfileDeleteTests|
|档案切换、角色视图|已实现|首页、提醒、问答、档案列表通过不同场景选档；`/me/current-profile` 后端另有能力|MedicationProfileService:83–174、220–252、477–495 按 ID 归并、关系与字段授权展示。档案查看、问答选档和本人默认档案有不同作用域。test-ai-profiles、test-family-care-roles|
|个人药品资料|已实现|profiles → profile-medicine-edit，`/medication-profiles/{profileId}/medicines`|ProfileMedicineService:41–93 读取需可达，修改需归属或主要联系人；profile_medicines 与公共目录及计划分盒库存分开。细分可读范围见第 8 节|
|发档案、附计划、补发|已实现|family、profiles、profile-detail、plan-list；`/family/care-requests`、`/family/transferable-plans`、`/family/care-requests/{id}/plans`|FamilyService:294–547、CarePlanHandoff 处理资格、接收方、计划快照、事务、确认、拒绝及撤回。支持不同关系，无需按姓名匹配。CareRequestPlanShareTests、test-care-handoff|
|授权管理与代操作|存在问题|family 的三个操作开关、关系撤销，`/family/relations/{relationId}/plan-permissions/{code}`|FamilyService:589–603 将部分能力开关交给照护人自身。有效关系校验和审计已做，但应确认授权主体。完整权限集合更新另有接口，当前 UI 并未覆盖每个权限码|
|传统邀请及角色遗留|部分实现|FamilyController 保留 invitations 创建、认领、接受、撤销；现用页面主流程为 care-requests|family_invitations 与 care_requests 共存。未发现独立医生或处方审核客户端。旧迁移与测试名不能用作现行医生业务验收|

### 4.2 计划、任务、库存、统计及触达

|能力|状态|前端和 API|关联数据与判断依据|
|---|---|---|---|
|计划录入助手|已实现|ai 内嵌、plan-entry 独立宿主，共用 M/components/plan-assistant/plan-assistant；手工表单、长文本、语音、包装、纸质、截图等入口|PlanImportService:70–114，`/plan-imports/manual`、`/extract`、`/extract-text`。模型提取走同意和校对，手工录入可绕开模型依赖。自动提取质量未验证|
|计划草稿与正式确认|已实现|保存为草稿、恢复、丢弃，正式确认走 `/plan-imports/{id}/confirm`|plan_imports 按 owner_id、purpose、profile_id 等区分。confirmed_result 防重，正式检查药品、剂量、周期、时点及库存，草稿允许不完整。PlanWorkflowTests、test-plan-assistant-draft|
|本人、未交接家人和授权后代录|已实现|录入页分标签，按类型与档案 ID 查看计划，目标通过 open-plan-list.js 和页面状态传递|PlanImportService:88–99、114–180，未交接与已授权账户走不同路径。plan_invitations、plan_origins。test-plan-list-entry|
|计划邀请与核对|已实现|plan-code，`/plan-invitations/{code}` 及 accept / reject，发送方可撤回未接收邀请|PlanImportService:314–344、525–624 处理有效期、目标档案、版本和重复确认；消息中心是入口，计划码无需用户手输|
|列表、历史和详情|已实现|plan-list、plan-history，`/reminders/plan-history` 和 `/{id}`|PlanHistoryRepository:56–101 过滤 care_pending、档案与状态，PlanHistoryController:26–34 另判服药记录权限。详情内展开，计划历史与事实分开。test-published-management|
|编辑、送审和替换|已实现|plans、plan-list、calendar，`/reminders/plans/{id}/revision` 及专用周期、药品、时间接口|PlanImportService:345–445、550–612 与 ReminderService:823–858。已交接改动走接收确认，原地修订与换药新版本不同，plan_revision 防旧表单覆盖。详见 5.3|
|启用、暂停、恢复、停止与撤回|已实现|计划卡、历史或日历按权限展示，pause / resume / enable / stop / withdraw|ReminderService:932–1072、PlanImportService:370–396。暂停取消未来未执行任务，恢复从后续安排继续；停止和撤回保留历史，撤回校验发送方及收件人，发站内通知。PlanDraftAndPauseTests|
|排程和未来首次提示|已实现|reminders、home、calendar，`/reminders`、`/reminders/calendar`|PlanImportService:633–668 按起止日、间隔与每日时间生成。ReminderService 的长期计划滚动分支另有窗口。列表区分今日计数和未来首条。RollingScheduleTests、CrossWeekReplayTests|
|确认、跳过、延后、补记|已实现|reminder-detail、提醒页快捷确认，`/reminders/{id}/actions`|ReminderService:336–435、549–674。授权、任务锁、状态条件和提前窗口；动作含 TAKEN、PARTIAL、MISSED、SKIPPED 及延后分支。服务支持的每个动作未必有独立按钮。ReminderConfirmWindowTests、ReminderDetailTests|
|服药事实和更正|已实现|records、reminder-detail，`/medication-records`、`PUT /reminders/{id}/intake`|列表需 VIEW_MEDICATION_RECORDS。更正和撤销需原记录人并检查有效记录，联动扣减与返还；旧事实可保留作废标记。ReminderService:466–505、1117–1130|
|分盒盘点、有效期与补货|已实现|录入页库存常展；plan-list 内库存编辑区，`GET/PUT /reminders/plans/{id}/inventory`|PlanInventoryService:39–221，校验档案、计划、药品、药盒、版本，旧盒不可漏交，补货新增盒。按可比单位合计和扣减。LowStockAlertTests、test-plan-stock|
|预测不足、低库存和临期|已实现|计划详情、消息中心、统计中的有效期清单；服务端重算与周期扫描|PlanInventoryService:226 起和 ReminderAlertService:165–305。区分数量不足与到使用日过期，低库存与缺口有状态，临期和过期去重。外部触达未验证|
|漏服预警与家属规则|已实现|reminder-settings、消息中心，`/reminder-channels/preferences`|ReminderPreferenceService、ReminderAlertService:39–163。单次预警和自动标记指向执行人，同计划连续两次后才通知有授权且开启接收的照护人。MissedDoseAutoRecordTests、test-care-reminder-fixes|
|消息、角标和已读|已实现|notifications，`/notifications`、`/notifications/{id}/read`、`/notifications/read-all`|NotificationService、NotificationRepository、user_notifications。已读不等于接收计划，不改变库存预警是否解除|
|公告阅读|已实现|消息中心卡片 → announcement-detail，GET `/announcements`|AnnouncementController 仅查已发布，按发布时间和 ID 倒序。详情按 ID 从新请求匹配，下架、网络失败和迟到响应分流。AdminAnnouncementTests、test-announcements-month|
|手机日历及文件导出|部分实现|reminder-detail 调用 wx.addPhoneCalendar；channels 下载 ICS；statistics 下载 CSV 后 wx.shareFileMessage|ReminderChannelController、StatisticsController、M/utils/api.js 与 request.js。接口和代码已接，权限、文件兼容、跨设备导入效果未验证|
|短信、微信订阅和台账|部分实现|channels、reminders，`/reminder-channels` 下的订阅、验证、发送开关及 deliveries|ReminderDeliveryScheduler、ReminderDispatch、WeChatReminderClient、SmsGateway。模拟、网关受理、失败与实际收到分别统计。ReminderDispatchTests、AdminDeliveryTests|
|自然月与报表|已实现|statistics，本月、上月、自定义、CSV，`/statistics`、`/statistics/export`、`/statistics/expiring`|StatisticsService:107–175，缺省起点为结束日期当月 1 日，结束日期默认今天。CSV 调用同一统计函数。StatisticsServiceTest、test-announcements-month|
|严格按时率和实际消耗|存在问题|statistics 页的「按时服药率」与报表耗用量|StatisticsService:214–266 依据终态统计 COMPLETED，未逐剂比较实际时间和计划时间，消耗按计划量估算。不能据此宣称严格的按时确认率或实际药品总消耗|

### 4.3 问答、录入、语音、设置

本节的模型类位置为 `J/ai/`。区分两种上下文尤其重要。页面帮助只需要页面和字段说明，档案问答会在服务器内检索经授权的数据。两者复用模型，但数据范围与历史记录不同。

|能力|状态|交互及接口|证据与边界|
|---|---|---|---|
|独立智能问答|已实现|`M/pages/ai/ai.js:340–400`，选择档案、快捷提问、文字或图片，POST `/ai/ask`|AiConversationService:95–210 做安全判断、取上下文、调用提供方、记录问答和来源。当前页普通发送等待整份响应。模型配置和实际回答质量未验证|
|授权检索和引用|已实现|问答标识当前档案，后端不接受前端自报的权限|AiAuthorizedContextRepository:49–104、160–213，档案与提醒读取分别核权，记录再查 VIEW_MEDICATION_RECORDS；根据分支组合健康字段、计划、任务、记录和本地资料。ai_sources、ai_citations。UserDataIsolationTests|
|药品说明书相关性|部分实现|目录详情和 AI 仅使用已发布版本|AiAuthorizedContextRepository:405–425 按药品选最新发布版本，但候选还受全局条数上限 5 限制。不能保证每次都包含问题涉及的药品。见 AdminLeafletTests|
|历史会话|已实现|`/ai/conversations` 查询、详情、改名、置顶、删除。小窗可在抽屉内恢复或新建|ai_conversations 按 requester_id、profile_id 隔离，ai_messages 存消息。页面帮助不等同于档案历史。历史能回显，不能由此证明模型理解所有历史轮次，当前提示构造主要使用问题和授权摘要|
|悬浮球和流式小窗|已实现|`M/components/ai-float-ball/index.*`、`stream.js`，底层 wx.request 分块，`/ai/ask/page/stream` 或 `/ai/ask/stream`|AiStreamController、AiStreamReader，处理 UTF-8、增量、结束与错误。自由拖动、边角调窗、键盘适配、收起及会话切换均有实现。test-ai-float。真机层级、跨页坐标与输入法未验证|
|小窗默认资料边界|存在问题|`ai-float-ball/index.js:138` 以是否有 profileId 初始化 consult，页面帮助另走 `/ai/ask/page` 等|有档案时可能直接进入档案问答。没有把未保存的整张业务表单自动序列化，但后端可拼接授权摘要。若要求默认只问页面，用例需覆盖有档案页及切档时的初始选择|
|文字、相机及附件|已实现|`M/components/ai-composer/index.*`、`M/utils/ai-media.js`，文字限 500 字，可拍照、从相册或聊天文件选图，`/ai/images`|仅图像路径，支持 JPG/JPEG、PNG、WebP，限制 6 MB。ai_images、AiVisionClient。图片上传和发送问题有不同处理时点。AiImageInputTests、test-ai-composer-ui|
|语音转文字|部分实现|`ai-composer/voice.js`、`M/utils/recorder.js`、`audio.js`，POST `/ai/transcriptions`|原生录音，公共输入栏短按阈值 600 ms、最长 60 秒，松手识别回填，允许修改后手动发送。AiSpeechService 做格式、额度等检查，AiSpeechClient:50–76 调用外部识别。没有依赖 WechatSI 的当前链路，授权、上传、识别质量未验证|
|多模态计划提取|部分实现|`plan-assistant/plan-assistant.js:773、805`，先转文字或准备图片，再确认提取，校对后保存|PlanExtractionClient、AiVisionClient 和外部提供方独立于手填能力。同意发送给提取模型的勾选不覆盖更早的语音转写步骤。识别服务不可用时应保留手工路径|
|自动朗读与手动控制|部分实现|`M/utils/reply-speech.js` 请求 WAV，`ai-float-ball/playback.js` 请求 MP3 并排队，设置页与喇叭共享偏好|AiReplySpeechController、LocalReplySpeech、ReplyMp3Service，完整文本后播报、停止和继续。音频合成引擎、转码、微信解码和静音环境需分别验证，存在 2 项音频测试跳过|
|从建议自动写提醒|未实现|AiController 暴露 `/ai/suggestions/{id}/apply`|AiConversationService:408–421 只审计并返回旧的 `/reminders/new` 提示路径，未写计划或任务。当前小程序无该路由。保留问答只读边界，建议收敛旧契约|
|提醒规则与个人偏好|已实现|reminder-settings 显式保存预警设置，AI 开关即时本机生效|ReminderPreferenceService 与 user_reminder_channels 持久化服务端规则。开关、坐标、自动读的存储范围并不一致，详见第 6 节|
|全局关怀模式|已实现|普通设置进入，关怀页右上调整偏好、确认退出。首页五模块及全业务页导航|M/utils/care-mode.js、M/components/care-bar/、M/utils/care-speech.js。代码与模拟测试已完成，微信真机效果未验证，详见第 7 节|

### 4.4 管理、运营与运行保障

后台组件全路径按 3.2 定位，接口入口集中在 `W/api/admin.js` 和 `J/controller/AdminController.java`，由 `J/security/SecurityConfig.java` 限制 ADMIN。管理服务常用 `J/repository/AdminRepository.java`、JdbcTemplate 和 audit_logs。管理端菜单隐藏不能替代服务端鉴权。

|功能|状态|前端 / 后端|判断依据|
|---|---|---|---|
|后台登录、用户与测试账号|已实现|管理员登录、用户列表、详情、测试账号，`/auth/admin/login`、`/admin/users`|AdminService:217–378，重置、驳回申请、测试账号、禁用与解禁，users、user_roles、password_reset_requests。AdminUserManagementTests、AdminAuthorizationTests。永久清理风险另列|
|告警处置、审计与投递查询|已实现|后台 alarms、audit-logs、deliveries，`/admin/alarms`、`/admin/audit-logs`、`/admin/deliveries`|AdminService:147–216、438 起、908 起。security_alarms、alarm_actions、audit_logs、reminder_deliveries。运维告警与个人服药预警分开|
|药品、分类、相互作用|已实现|药品列表与表单、分类、相互作用，`/admin/medicines`、`/admin/medicine-categories`、`/admin/medicine-interactions`。小程序通过 `/medicines` 查询|AdminService:590–859，medicines、medicine_categories、medicine_category_versions、medicine_interactions、medicine_allergens。维护目录不等于提供临床处方。AdminCatalogTests|
|说明书维护|已实现|AdminLeafletListView，按药品查询与新增，按说明书 ID 编辑与切换状态|AdminService:1027 起，medicine_leaflets 同药版本唯一，DRAFT / PUBLISHED / RETIRED，发布审核人与时间，三个写入口清 medicineCatalog 缓存并审计。V55、AdminLeafletTests。部署库应用情况未验证|
|公告发布与下架|已实现|AdminAnnouncementListView，`/admin/announcements` → `/announcements` → 小程序消息中心详情|AdminService:860–890，announcements 状态影响用户可见性。没有把普通消息已读作为公告阅读凭据|
|问答审核|已实现|AdminAiReviewView，`/admin/ai-conversations` 及其消息、审核、删除|AdminService:931–1000 对会话执行管理操作，review_status 区分审核状态。AdminAiReviewTests。运维账号能接触敏感内容，应限制权限和留存|
|演示降级与真实后台|部分实现|`W/api/request.js`、`W/mock/dataset.js` 与说明书页|演示会话有专用回退条件，部分新功能要求真实服务。模拟会话的结果不能证明数据库写入或已产生审计|
|敏感字段与缓存|部分实现|CryptoService、DemoModeGuard、application.yml、scripts/start.ps1|有 AES 加密、旧开发数据兼容与模拟模式限制。运行密钥策略、全量重加密、Redis 命中和多实例失效未验证|
|独立医生、处方审核、Web 会员端|未实现|当前路由和 Controller 无相应完整操作链|V27、V31、V32 等迁移有退役清理，旧测试、表名和遗留注释不算现有模块。属于当前范围外，不建议直接恢复|

## 5. 数据、权限与完整业务链路

### 5.1 从迁移还原模型

依据 `database/migrations/V1__initialize_medication_reminder_schema.sql` 及后续增量 SQL、各 Repository 的实际查询和 `backend/src/test/resources/isolation-schema.sql`。以下是核心关联，包含代码关联，不把每个 ID 都视作数据库外键。V55 是文件最高版本，实际实例的 Flyway 历史、校验和及脏数据未验证。

|对象与表|关键字段及关系|读写要点|
|---|---|---|
|users、roles、user_roles|用户 id、status、password_hash、password_set、phone_hash、id_card_hash，角色映射|账号认证、状态与版本校验。查找摘要与可解密内容用途不同。V36、V37、V45、V47|
|sms_verification_codes、password_reset_grants、login_logs、phone_verification_events|账号或号码、用途、有效期、尝试和消费状态|登录、设密、重置和验证使用各自约束，重置凭证不能代替登录。历史 refresh_tokens 建表不代表当前小程序有自动续期协议|
|medication_profiles、medication_profile_drafts|id、profile_type、owner_user_id、primary_contact_user_id、created_by、source_profile_id、status|当前归属、原创建人和联系人分离。健康字段和草稿敏感内容需按权限读取。V39–40、V46、V48|
|family_relations、care_authorizations|profile_id 与 related_user_id 构成关系，family_relation_id 指回关系，permission_code、granted_by、expires_at、revoked_at 控制有效性|关系成立不代表默认拥有全部操作。旧 family_invitations 与新申请分开|
|care_requests|requester_id、target_user_id、offered_profile_id、profile_id、relation_id、status、expires_at、plan_bundle、plans_only、start_reminder|一条待处理请求可以只交接档案、带计划或补发计划。V41–44、V50、V52|
|plan_imports、plan_invitations、plan_origins|草稿与目标、接收账号、target_profile_id、confirmed_result、accepted_result、base_plan_id、base_revision、change_kind、before_json|草稿、接收确认和计划来源分离，V22、V29、V44、V53。邀请 ID、草稿 ID 和已生效计划 ID 不通用|
|medication_plans|id、profile_id、medicine_id、created_by、start_date、end_date、schedule_rule、status、reminder_enabled、care_pending、shared_by、withdrawn_at、plan_revision|一档案可有多份同药计划，提醒开关和是否待交接独立。版本控制与库存 stock_revision 分开|
|reminder_tasks → medication_records|任务 plan_id、scheduled_at、source_task_id、postponed_until、status；记录 reminder_task_id、actor_id、action、actual_at|一份计划对应多次任务，延后任务可追溯原时点，事实更正要识别有效记录。统计不能直接按关联行数累加|
|profile_medicines、medicines、medicine_leaflets|档案药品属于 profile_id，目录药品按 medicine_id 关联版本 version_label、status、reviewed_by、published_at|档案资料和公共说明书不会直接变成计划药盒。V38、V55。分类、相互作用及过敏原是补充资料|
|plan_stock_boxes、plan_stock_drafts、plan_stock_allocations|盒 id、plan_id、medicine_id、quantity、unit、expiry_date、loose、package_size；草稿键为计划和账号；分配键为 record_id 和 box_id|V51 按盒管理，记录分配用于返还。盒关联计划、分配关联盒和事实且有级联删除，评估物理清理时要纳入|
|plan_stock_issues、low_stock_latches、reminder_alerts、missed_dose_streaks|计划和风险类型、episode、first_short_date、amount、unit；连漏按 profile_id 和 plan_id 计数|缺口解除、低库存再次触发、消息已读和家属连续漏服通知分别维护。V28、V35、V49、V51|
|user_reminder_channels、reminder_rule_exclusions、reminder_deliveries|user_id、预警开关与时间、snooze_minutes / count、subscribe_credits；任务和原时点快照；投递关联 alert_id、profile_id、subscription_id|账号规则、旧时点豁免和渠道投递各有职责。V23、V49、V51、V54|
|user_notifications、announcements|个人消息与目标账号、跳转、已读相关，公共公告是 id、title、content、status、published_at|个人消息归账号，公共公告按发布状态实时查询。V34|
|ai_conversations、ai_messages、ai_images、ai_citations、ai_sources|requester_id + profile_id、会话状态和 review_status、消息和引用|历史按请求人和档案隔离。审核、删除及图片访问各有额外边界|
|audit_logs、security_alarms、alarm_actions|操作者、动作、对象与结果、处置轨迹|管理操作与用户收到的提醒分开。V33 系统动作还需与真实操作者区分|

### 5.2 权限如何生效

1. `J/security/SecurityConfig.java` 放行认证前缀、健康和文档等路径，`/api/v1/admin/**` 必须 ADMIN，其余默认认证。JwtAuthenticationFilter 与 JwtService 检查登录身份。认证前缀下的具体身份操作仍应检查方法内约束。前端选择、按钮显隐和传入的 ID 不能授予服务端权限。
2. `MedicationProfileService:110–174、196–217` 把“本人档案”“当前账号拥有或主要联系”“仍在代建维护”和“家属获授权”分开。本人判断检查所有者，较宽的 isOwnProfile 还覆盖主要联系人。普通照护关系通过有效关系、授权码、撤销及过期时间判断。档案同 ID 去重，不用称谓、姓名、联系人号码判断归属。
3. `FamilyService:33–41、517–520` 默认 VIEW_PROFILE、VIEW_REMINDERS；可选择 ADD_OTC_REMINDER 和 CONFIRM_MEDICATION。EDIT_OWN_REMINDER、DELETE_OWN_REMINDER、VIEW_MEDICATION_RECORDS、MANAGE_EMERGENCY_CONTACT 分属不同动作。后续开关的授权主体有待复核。`ReminderService:824–855` 还检查计划归属和是否需要接收确认。
4. 查询提醒、读取服药记录、统计和问答不是同一个权限入口。ReminderService:102、1122 分别检查提醒和记录。StatisticsService:62、121 检查提醒。AiAuthorizedContextRepository:123–130 对档案问答检查档案及提醒权限，取事实另按记录权限。服务端返回字段是否应进一步收紧见第 8 节。

### 5.3 从建档到提醒与记录

|阶段|关键动作与状态|边界和回查路径|
|---|---|---|
|建档|本人创建本人档案，代建家属档案可处于尚未认领状态。草稿不进入正式列表查询和排程|MedicationProfileService、MedicationProfileDraftService。分清 profile_id、创建账号及未来接收账号|
|发送|发送人选择接收账号、档案及可选计划和提醒方式。FamilyService 校验资格、目标、关系和计划范围，照护申请有效期按 7 日规则|FamilyService:294–429，care_requests。查看消息或标已读不会完成接收|
|接收和授权|接收人确认，事务内建立或衔接关系。MedicationProfileRepository.claimDependent:51–56 更新原档案归属及主要联系人，保留原创建人|FamilyService:465–547。当前交接复用同一 ID。V42、V46 的旧副本字段说明只表明历史方案，不可据此合并同名档案|
|附带和后发|CarePlanHandoff:131–183 交接时把相关计划置待发送、关提醒并处理待执行任务，再对核验过的选中项解除 care_pending。未选计划与已接收但未启用的计划有区别|未接收的计划不能用“提醒关闭”简单代替。授权后可用 plans_only 补发。已接收且未启用时列表应可见，提醒清单不生成待服任务|
|另一种计划入口|PlanImportService:314–344、525–624，已有档案下代录、修订或替换走计划邀请，时效 72 小时，核对目标与结果，确认后生效|不要把 plan_invitations 和 care_requests 的状态混查。EDIT 原计划修订，换药或替换可关联前计划，拒绝或待确认不应提前切换|
|回执和列表|`M/utils/care-receipt.js` 按结果定位提醒 Tab、plan-list 或 profile-detail。提醒页校验目标档案后刷新计数、筛选和清单|PlanHistoryRepository:56–101、ReminderRepository:125–138。排查时顺序核对接收人、档案 ID、计划 ID、待交接标志、开关、日期、实际任务和页面参数|
|排程和变更|PlanImportService:633–668 依据生效范围、频率和时点排程。暂停取消后续待执行项，恢复从后续开始。停止、定向撤回与删除不能共用同一个状态判断|ReminderService:932–1072。旧记录通过原任务保留。多种修改入口并存，需回归旧版本、并发确认、已暂停时批准修订和跨日场景|
|确认与更正|核身份、记录权限、时窗与当前状态，再写入事实、更新任务、扣可匹配单位的实际数量，后续纠错按记录分配反向调整|ReminderService:336–505。普通确认有提前 120 分钟上限等条件。历史显示、补记与库存重新计算必须用相同原任务定位|
|不足和预警|以剩余任务预测，每个日期优先匹配到时未过期且单位可比的早到期药盒，预测不实际扣减。补货重算，消息已读不消除风险|PlanInventoryService:171、226 起。单位归一有限，例如 ml 与毫升，不根据药名推断规格换算。未知库存需盘点；散装有少于半盒及短期确认条件，未见统一短期天数定义|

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
|选档和跳转|globalData 中 user、profileId 是基础状态，activeReminder、aiEntryMode、carePlanTarget、pendingDraftId、reminderProfileId 等承载业务意图。`M/utils/open-plan-list.js`、`care-receipt.js` 处理跨页参数|业务意图应使用后即清。不能把临时查看家属档案写成永久本人档案，不能从无授权档案悄悄回退|
|首页和提醒刷新|`M/pages/home/home.js:52–111` 优先本人或当前档案，在可选范围有限时另有兜底。`reminders/reminders.js:105–149` 校验指定 ID 并刷新。`M/utils/reminder-doses.js` 归并剂次|切档、返回和异步加载要同时关注页面标题、计数、列表及过期响应。首页默认档案不一定是刚在档案列表中查看的对象|
|导航与视觉|`M/custom-tab-bar/index.*` 管理四个 Tab、选中态和实际高度上报。`M/app.wxss` 定义卡片、按钮、标签等，页面和组件存在局部 WXSS|原生 Tab 只对已注册目标使用 switchTab。自定义组件样式隔离、局部 px 与 rpx、固定栏和安全区都要单独核对|
|组件挂载|`M/app.json` 和各 WXML。22 个页面模板直接包含悬浮组件，plan-entry 由 plan-assistant 宿主覆盖，AI 页按模式切换，登录和重设密码无悬浮入口|组件为页面实例，共享开关和坐标，不是一个跨所有页面永久存在的聊天对象。页面隐藏、组件销毁时注意取消请求、释放监听和录音|
|表单复用|`M/utils/profile-fields.js`、`plan-stock.js`、`format.js`、`idcard.js`，`M/components/plan-assistant/`|表单未提交值、服务端草稿、正式记录是三个层次。页面 onShow 不应直接重置未保存表单。档案和计划草稿不能混用|
|后台状态|`W/stores/`、`W/api/http.js`、`W/api/request.js`、`W/router/index.js`|Pinia 和后台会话由 Web 独立管理。小程序设置及登录缓存不与后台共享|

### 6.2 各项设置究竟保存在哪里

- 服务端预警设置通过 `M/pages/reminder-settings/reminder-settings.js:37–122` 加载快照、比较 dirty、校验和显式提交，失败保留输入。保存在 user_reminder_channels。库存数量、阈值、药盒日期属于具体计划。
- `M/utils/ai-float.js:3–111` 将启用状态和坐标按当前账号分键存入设备，初始关闭；另有 float_ball_pos 与归属标记。`ai-float-geometry.js` 负责视口限制，临时收窄时应区分显示坐标和已存坐标。悬浮聊天内容属于组件实例，档案历史另从服务端取。
- 自动朗读未设置时默认开启，独立问答、悬浮窗及两套设置共用 `M/utils/ai-float.js` 的读写与通知。当前账号通过 `M/utils/care-mode.js` 保存偏好，原设备键 autoSpeakAi 在首次识别账号时迁入。退出登录清除会话与临时缓存，通过白名单恢复本机关怀偏好。悬浮球本身的开关和位置仍沿用原存储周期。

### 6.3 AI 与音频复用界线

- `ai-composer` 统一输入事件、录音手势和媒体，父级决定发送路径和会话标识。独立问答普通 HTTP 与小窗 SSE 共享权限和内容服务。切档应同时清理旧会话标识、迟到的流、待播音频和图片引用。模型不可用时应保留文字和人工操作路径，不得把本机有配置等同于服务可用。
- 语音录入沿“设备录音 → 自有后端 → 配置的识别提供方 → 可编辑文本”。问答和提取服务可向配置的模型提供资料。麦克风授权、对处理目的的说明、模型资料选择和服务端档案权限各自独立。输入、文字回复自动读和未来的按钮名称读应是三个独立行为。
- 语音输出沿“完整回复 → 后端本地合成 → 小程序音频上下文”。`AiReplySpeechController` 限制文本长度，`LocalReplySpeech` 有 Windows SAPI 与支持普通话的命令行引擎分支；`ReplyMp3Service` 依赖 FFmpeg，临时 MP3 有访问者校验、120 秒期限和 24 份上限。WAV 与 MP3 播放器并存，长队列、页面切换与录音抢占需统一协调。

## 7. 关怀模式开发进度与验收（2026-12-28）

### 7.1 操作入口和行为

1. 普通模式进入「我的 → 设置 → 关怀模式」。如有未保存的预警修改，先提示保存，避免跳转丢失。首次默认大字，后续恢复当前账号的选择。首页右上角的「设置」打开关怀专属窗口，切换立即生效，点「完成」收起。
2. 关怀首页展示档案、今日待确认数量、下一次提醒和重要未读消息。点击「朗读功能」依次读出五个模块，点击「停止朗读」结束。切页不自动重读。用药管理可展开子入口，「更多服务」保留我的、普通业务设置和统计。
3. 子页栈内显示「返回」，Tab 或单页栈显示「首页」。点击「退出关怀模式」需确认，取消保持原状，确认仅切布局，不清登录、不重建表单、不执行任何服药或授权请求。
4. 模式开关、字号、模块朗读、倍速和 AI 自动朗读按账号保存在本机，不提供跨设备同步。已有设备级自动播报值没有历史归属信息，兼容时归首次读到该值的登录账号。关怀模式和普通模式共用一个 AI 朗读开关。模块点读与成功提示受「功能模块朗读」控制，试听可以独立触发。

### 7.2 已落地的代码

|能力|状态|涉及文件与实现|
|---|---|---|
|账号级状态和入口|已实现|`M/app.js`、`M/utils/care-mode.js`、`M/pages/reminder-settings/`。本地 care.preferences.v1 只接受结构化显示偏好。Page 的 onLoad、onShow、onHide、onUnload 包装保留原回调。切换偏好通过订阅同步，不重跑页面业务加载|
|全局导航|已实现|`M/app.json`、`M/components/care-bar/index.*`、`M/custom-tab-bar/index.*`、23 个业务页 JS 与 WXML。保留四条 Tab 和全部原路由，关怀版不渲染原 TabBar。首页按菜单胶囊和状态栏留空，原生导航子页使用内容区顶部|
|今日服药|已实现|`M/pages/home/` → reminders → reminder-detail。沿用首页接口、选档 ID、剂次归并、今日计数、查看/确认权限、补记、延后和订阅逻辑。提醒工具收纳到更多。成功记录后才触发固定语音|
|用药管理|已实现|profiles、profile-detail、plan-list、plans、records、calendar 等复用原数据源。使用当前 profileId，未选择时先由档案入口选择。库存编辑继续使用既有计划和药盒 ID|
|AI 问答与录入|已实现|`M/pages/ai/`、`M/components/ai-composer/`、`plan-assistant/`。输入方式有明确语音和键盘文字，中文整句分段只影响阅读。保留历史、图像、手动发送、档案校验与原模型。关怀模式从录入回到问答时保留已挂载表单并隐藏其悬浮入口|
|家庭照护|已实现|family、plan-code、`M/utils/care-receipt.js`，原有关系、申请、核对、接收及按授权显示的联系方式。计划接收成功才朗读回执。没有增加拨号、读取完整号码或新的代操作权限。第 8 节的注销与授权策略风险不在本次处理范围|
|消息与预警|已实现|notifications、announcement-detail、`M/utils/care-notices.js`。未读申请与预警优先，保留普通消息及公告。后端部分消息共用 SYSTEM 类别，使用标题、跳转链接与未读标记辅助排序，不代表实时申请状态，也不改变已读或风险解除规则|
|两档排版|已实现|`M/app.wxss` 和局部样式。正文 17 / 20 px，重点信息 24 / 26 px，主要按钮通常至少 52 px，工具按钮至少 48 px。针对剂次卡、档案表单、弹层、消息、历史及输入组件单独适配。全端可见性待验证|
|悬浮问答|已实现|`M/utils/ai-float.js`、`ai-float-geometry.js`、`M/components/ai-float-ball/`。不扣除已隐藏底栏的高度，关怀小窗提高最小宽高并限制在视口内，键盘空间不足时优先输入。保留原生自由拖动和蓝球图标|
|点读与高亮|已实现|`M/assets/care/` 含 5 个 SVG 和 8 条通过本机普通话合成的固定 WAV。`M/utils/care-speech.js` 使用稳定标识，onPlay 后高亮，onEnded 切换，暂停、错误、离页和中断清理。固定词不走问答模型，不含档案和药品信息|
|共享音频与语速|部分实现|`M/utils/speech-focus.js`、`reply-speech.js`、`M/components/ai-float-ball/playback.js`、`ai-composer/voice.js`、`plan-assistant/plan-assistant.js`。统一播放权和过期回调保护；启用时为本地 WAV、AI WAV / MP3 设置 0.8、1.0、1.2 倍并检查读回，不支持时提示。真机可听语速和系统中断未验证|

**语速依据。** [微信小程序官方 API 类型定义](https://github.com/wechat-miniprogram/api-typings/blob/master/types/wx/lib.wx.api.d.ts#L7150-L7153) 对 InnerAudioContext.playbackRate 标注基础库 2.11.0 起、范围 0.5–2、Android 6 及以上。本机开发工具私有项目配置为 3.18.1。API 范围和属性读回不能证明所有机型的解码器都会正确调速。本轮未改后端合成协议。若真机出现属性可写而音频速度不变，再评估在 AiReplySpeechController、LocalReplySpeech、ReplyMp3Service 中选配服务端倍速，与客户端互斥，避免二次变速。

### 7.3 本轮验证与剩余事项

|环境|实际结果|证据和边界|
|---|---|---|
|Node 与静态校验|`node .tmp/check-miniprogram.js` 通过。`node --test scripts/test-*.cjs` 共 21 组 170 项通过，0 失败、0 跳过|新增 `scripts/test-care-mode.cjs` 16 项。合成账号与虚构档案验证进出、偏好、路由、表单、任务与库存数据一致、失败不读成功、重入、晚到回调与高亮。音频为模拟播放器事件和属性测试|
|开发者工具编译器|随工具安装的 wcc、wcsc 分别编译 30 份 WXML、31 份 WXSS，退出码 0|只验证模板和样式编译。微信开发者工具交互模拟、二维码预览、上传均未验证|
|布局抽查与文件|Edge 离线抽取顶部工具栏、首页模块卡、提醒卡和日期输入区，320 / 375 / 430 px 与两档字号共 24 组，未检测到元素溢出。8 份 WAV 为 16 kHz 单声道且有非零采样|抽样使用转换后的 HTML 与 WXSS，不覆盖全部微信原生控件。音频文件可读不代表手机已播放|
|后端 H2 隔离测试|LowStockAlertTests 15 通过、CareRequestPlanShareTests 31 通过、MissedDoseAutoRecordTests 12 通过、UserDataIsolationTests 12 通过和 1 跳过。合计 4 类 71 项，70 通过，0 失败和错误|跳过项依赖 TEST_MP3。验证同药分计划、重复确认不重复扣、撤销返还、预警、授权限制和计划交接。仅此次子集重新执行，不与已有全量结果累加。未连真实业务库|
|Android / iOS|**未验证**|待验证小屏与横屏、原生键盘、读屏、授权拒绝、AI 录音与音频互斥、切档、系统打断、慢中快三档实际时长、真机触摸高亮与长表单。真实微信通知与短信不在本轮验收范围|

后续真机建议用同一合成账号和虚构档案，对比两种布局的档案、计划、剂次、记录、药盒与预警 ID，验证拒绝授权及退出后的数据边界。以固定试听音频分别计时，检查取消、切页和锁屏恢复均不会误播，记录机型、系统版本、基础库、音源格式和结果。

### 7.4 关怀模式交付文件清单

以下仅列本轮涉及的路径。未跟踪的公告详情页原本已在工作区，本轮只为它接入共用布局和状态。仓库里原有的公告、说明书、自然月统计、配置等未提交改动与本轮分别计算。

<details>
<summary>新增小程序文件与自动化测试</summary>

- `miniprogram/assets/care/accepted.wav`
- `miniprogram/assets/care/ask.svg`
- `miniprogram/assets/care/ask.wav`
- `miniprogram/assets/care/family.svg`
- `miniprogram/assets/care/family.wav`
- `miniprogram/assets/care/manage.svg`
- `miniprogram/assets/care/manage.wav`
- `miniprogram/assets/care/news.svg`
- `miniprogram/assets/care/news.wav`
- `miniprogram/assets/care/sample.wav`
- `miniprogram/assets/care/saved.wav`
- `miniprogram/assets/care/today.svg`
- `miniprogram/assets/care/today.wav`
- `miniprogram/components/care-bar/index.js`
- `miniprogram/components/care-bar/index.json`
- `miniprogram/components/care-bar/index.wxml`
- `miniprogram/components/care-bar/index.wxss`
- `miniprogram/utils/care-mode.js`
- `miniprogram/utils/care-notices.js`
- `miniprogram/utils/care-speech.js`
- `miniprogram/utils/speech-focus.js`
- `scripts/test-care-mode.cjs`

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
|P0|`AccountDeletionService:62–67、98–147、179` 将 owner、主要联系人或 created_by 匹配的档案列入清理，且另按 created_by 选计划。交接保留原创建人。`ClosedAccountCleanup:38` 启动时可对历史注销账号调用此服务|交接后删除创建账号可能把他人已接收的档案、计划、事实和会话纳入删除范围，或因约束失败回滚。保护查询也包含创建人条件。实际受影响行数未验证|在隔离库模拟创建人交接给另一账号，先只读列出清理候选、引用和级联，断言接收方档案与既往事实不变。明确所有权再考虑清理，勿直接跑生产删除|
|P0|`M/pages/family/family.wxml:94–109`、`FamilyService:589–603`、`FamilyRepository:128–135` 明确允许有效关系中的照护人为自己调整编辑、自建计划删除、代确认三项授权|可能与接收人首次未勾选代确认的意愿冲突。已确认是现有策略，未证明可访问其他关系或绕过全部权限|用最小权限关系分别验证关闭与重新授予、审计主体、被照护方知情状态及撤销后行为。确认产品规则是否应只允许本人授予、照护人自行放弃|
|P1|`StatisticsService:62、121` 依赖查看提醒，`ProfileMedicineService:41` 按档案可达读取；`MedicationProfileService:488–493` 并非所有字段均受 full 保护|无查看服药记录权限者可能仍见汇总、药品资料、性别和身高等字段。是否应允许需明确|用只读档案、仅看提醒、不看记录、已撤销四种身份对比 API 及 CSV、AI 引用字段|
|P1|`statistics.wxml:37` 标为按时服药率，`StatisticsService:226–246` 实际为已完成 ÷（已完成 + 漏服），用量为计划剂量乘完成次数|迟到、补录、部分服用与严格准时率或实际扣减不一致。页面写有公式，但标题与开题“按时”有差距|先定义准时窗口、延后基准及分母。用按时、迟到、部分、补录、跳过、取消和跨月分别验证页面与 CSV，未定义前按完成率讲解|
|P1|`AuthController:112` 退出方法为空；`M/app.js:29、63` 另有 5 分钟后台锁|主动退出本机不等于服务端按会话吊销。后台时间达到阈值会再次展示登录|区分账户改密使旧会话失效、本机退出与单会话撤销。用隔离账号确认服务端会话策略、进后台和刷新|
|P1|`ai-float-ball/index.js:138、417`、`AiSpeechClient:50–76`、`plan-assistant.js:773、805`|有档案时默认问答可使用授权摘要，转写音频在提取同意之前就可能发往识别提供方|用虚构输入核对页面帮助、档案问答、转写及提取四条请求的字段和提示时点。禁止用真实病史做日志样本|
|P1|`CryptoService:52–68、100–101、138–140` 有开发回退和旧密钥读取兼容，DemoModeGuard 的生产条件不能替代密钥验收|本机有配置项不证明运行进程采用或既有数据已全部重加密。仅轮换密钥可能破坏查找和解密|先在离线副本验证备份恢复、旧密文读、新写、手机号索引和关闭兼容后的可读性，检查生产缺密钥应失败|
|P1|`V55__admin_leaflet_source.sql`、`AnnouncementController.java`、`AdminLeafletListView.vue` 等仍为未跟踪文件|只用当前提交或只导出已跟踪差异将丢功能，前后端和 schema 可能不同步|交付包同时核对新文件、迁移、测试和启动说明，使用空白测试库与升级测试库分别验证|
|P2|公告详情重新请求整个公告列表。两个家庭发送通道、计划编辑与日历快捷改动、WAV 与 MP3 播放路径并存|公告量增大时重复取全文；相同业务规则可能在入口间漂移|先测试下架和弱网，再考虑单条已发布查询。复用权限校验、修订确认、音频停止和错误处理，避免拆出平行服务|
|P2|`AiConversationService:418–421` 保留无页面的旧跳转，`ReminderService:843` 等仍有医生改版提示；`scripts/test-ai-widget.cjs` 名称沿用旧称|旧路由和文案可能误导演示。旧测试文件名不代表已删除组件仍上线|逐项核验引用再清理。普通微信登录、独立医生审核均不作为当前演示入口|
|P2|设置本机存储范围及主动退出清空行为不同，散装短期时长、统一剂量换算规则未明确|用户可能感到偏好丢失；不能宣称任意单位都自动扣减|明确偏好是否跨登录、跨设备及短期定义。用不可换算单位检查提示和库存保护|

### 8.2 近期变更与运行条件

- 最近提交 `1b1b534` 恢复连续两次漏服家属预警并收尾系统功能；此前 `aadc0ac`、`0c17588` 调整悬浮图标及外观。入场时 `git status --short` 为 31 个已跟踪修改和 8 个未跟踪项（目录按一项计）。报告新增不包含在该基数内。
- 现工作区新增或修改的功能集中在说明书维护与 V55、发布公告查询和消息中心详情、自然月统计、旧数据解密兼容、启动配置和对应测试。旧文档或较早日志的页面数量和测试总数不可代替本快照。操作清单可参阅 `docs/答辩前配置与验收清单.md`，接口契约另见 `docs/api-contract.md`，以实际控制器为准。
- `launcher.env.example`、`scripts/start.ps1`、`backend/src/main/resources/application.yml` 要合并看。本地忽略文件中有加密和 AI 相关配置键，本报告不记录值。默认简单缓存，Redis 需确认 CACHE_TYPE、REDIS_HOST、REDIS_PORT、REDIS_HEALTH_ENABLED 及实际命中和失效。Redis 运行未验证。
- 真实短信、实名和微信需要分别部署提供方，核对 SMS_PROVIDER、网关签名或模板、实名提供方、小程序平台身份、订阅模板和用户授权次数。DemoModeGuard 有生产启动限制。还需检查小程序请求、上传、下载合法域名、HTTPS、流代理缓冲、隐私声明和真机授权。模拟提供方和测试桩不证明送达。
- 模型与音频要分别核对 AI_PROVIDER、文本和视觉模型、转写服务、AI_LOCAL_TTS_EXECUTABLE、转码程序及普通话语音资源。应用启动还会触发 Flyway、Quartz 和历史注销清理，这也是本次不启动服务核验的原因。

## 9. 原审查的测试证据与毕业设计验收建议（关怀模式增量见第 7 节）

### 9.1 实际结果

本次只执行了经检查不写文件的小程序静态脚本、只读源码统计和历史报告核对。未重新执行 Maven、Node 单元套件、Vite 构建、数据库迁移或外部调用。时间均为本机 2026-12-28 的报告文件时间。历史测试只能说明当次环境的结果。

|检查|证据|结果|限制|
|---|---|---|---|
|后端历史套件|`backend/target/surefire-reports/TEST-*.xml`，08:39–08:40 同批，辅助日志 `.tmp/leaf-final.log`|42 类、310 项、308 通过、0 失败、0 错误、2 跳过|AiStreamReaderTest 和 UserDataIsolationTests 各 1 项因缺少 TEST_MP3 跳过。00:41 单独的 CareFlowProbeTests XML 不计入本批|
|小程序静态检查|本次只读运行 `node .tmp/check-miniprogram.js`|STATIC CHECK OK，退出码 0|检查标签配对、声明式事件方法、JSON、页面和组件文件完整性。不是微信编译器或真机验证|
|小程序历史脚本|`.tmp/announcement-detail-tests.log` 08:58，`scripts/test-*.cjs`|20 个脚本文件，154 项通过、0 失败、0 跳过|较早 `.tmp/finish-node.log` 为 153 项，未重复相加。Node 模拟不代表原生触摸、录音及网络均正常|
|后台历史测试|`.tmp/finish-frontend.log` 08:48，`frontend/tests/*.test.mjs`|41 项中 9 通过、0 失败、32 跳过|跳过主要关联已下线 Web 用户端，不能说 41 项全部通过。管理员视觉与真实操作仍需补测|
|后台构建|`.tmp/finish-build.log` 08:48|Vite 有构建成功记录，耗时 2.76 秒|不证明生产资源路径、反向代理或登录可用|
|微信开发者工具、真机和外部服务|本次无现场验收|**未验证**|包括微信预览、上传、iOS / Android、长连接、后台唤醒、真实推送、麦克风和媒体权限、文件分享、Redis、模型及语音质量|

### 9.2 建议按以下顺序收尾

1. **先守住数据边界。** 用隔离测试库和虚构账号完成建档、仅交档、附带、补发、撤销、拒绝、重复确认、创建人注销和撤权。核对 profile_id、plan_id、权限行、任务数与事实记录，禁止以姓名比对或操作现有用户资料。
2. **再确认指标。** 用同档同药双计划、不同到期日、迟到和部分服用、跨月及未来生效数据回放。核对确认与撤销、连续两次家属预警、未授权者不可见、CSV 与页面数值、旧计划历史不变。
3. **验证可重复部署。** 在受控环境验证 V1 至 V55 新建与升级、隔离 schema 差异、回滚和密钥兼容。随后在 `backend/` 运行 `mvn -q -o test`、根目录 `node --test scripts/test-*.cjs`、在 `frontend/` 运行 `node --test tests/*.test.mjs` 和 `npx vite build`，保存真实结果，补齐音频环境或保留跳过说明。
4. **最后做真机演示。** 分别验证档案切换、公告下架、家庭接收直达、今日计数、日历 / CSV、录音拒绝、流中断、悬浮层不挡操作、静音、退后台、账号切换。每个结果标明设备、环境、时间、角色、预期与实际。现场若只能演示站内消息，明确外部渠道未验证。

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
|`AuthController.java`|115|POST|`/api/v1/me/close-account`|
|`AuthController.java`|129|POST|`/api/v1/auth/password-reset-requests`|
|`AuthController.java`|141|PUT|`/api/v1/me/profile`|
|`AuthController.java`|157|POST|`/api/v1/me/avatar`|
|`AuthController.java`|163|PUT|`/api/v1/me/avatar`|
|`AuthController.java`|170|POST|`/api/v1/me/password`|
|`AuthController.java`|181|POST|`/api/v1/me/password/code`|
|`AuthController.java`|187|POST|`/api/v1/me/password/set`|
|`AuthController.java`|202|POST|`/api/v1/me/current-profile`|
|`AuthController.java`|208|GET|`/api/v1/health`|
|`AvatarController.java`|36|GET|`/api/v1/avatars/{fileName}`|
|`FamilyController.java`|29|GET|`/api/v1/family/relations`|
|`FamilyController.java`|35|GET|`/api/v1/family/invitations`|
|`FamilyController.java`|43|POST|`/api/v1/family/invitations`|
|`FamilyController.java`|56|POST|`/api/v1/family/invitations/claim`|
|`FamilyController.java`|63|POST|`/api/v1/family/invitations/{id}/accept`|
|`FamilyController.java`|76|DELETE|`/api/v1/family/invitations/{id}`|
|`FamilyController.java`|82|PUT|`/api/v1/family/relations/{relationId}/plan-permissions/{code}`|
|`FamilyController.java`|88|PUT|`/api/v1/family/relations/{relationId}/authorizations`|
|`FamilyController.java`|96|DELETE|`/api/v1/family/relations/{relationId}`|
|`FamilyController.java`|109|GET|`/api/v1/family/care-requests`|
|`FamilyController.java`|116|GET|`/api/v1/family/care-requests/eligibility`|
|`FamilyController.java`|122|POST|`/api/v1/family/care-requests`|
|`FamilyController.java`|128|GET|`/api/v1/family/transferable-plans`|
|`FamilyController.java`|133|POST|`/api/v1/family/care-requests/{id}/plans`|
|`FamilyController.java`|140|GET|`/api/v1/family/care-requests/by-code/{code}`|
|`FamilyController.java`|147|POST|`/api/v1/family/care-requests/{id}/approve`|
|`FamilyController.java`|154|POST|`/api/v1/family/care-requests/{id}/reject`|
|`FamilyController.java`|161|DELETE|`/api/v1/family/care-requests/{id}`|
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
|`NotificationController.java`|36|POST|`/api/v1/notifications/read-all`|
|`PhonePasswordResetController.java`|20|POST|`/api/v1/auth/password-reset/code`|
|`PhonePasswordResetController.java`|25|POST|`/api/v1/auth/password-reset/verify`|
|`PhonePasswordResetController.java`|30|POST|`/api/v1/auth/password-reset/complete`|
|`PlanHistoryController.java`|18|GET|`/api/v1/reminders/plan-history`|
|`PlanHistoryController.java`|25|GET|`/api/v1/reminders/plan-history/{id}`|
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
|`PlanImportController.java`|62|GET|`/api/v1/plan-invitations/{code}`|
|`PlanImportController.java`|64|POST|`/api/v1/plan-invitations/{code}/reject`|
|`PlanImportController.java`|66|POST|`/api/v1/plan-invitations/{id}/withdraw`|
|`PlanImportController.java`|68|POST|`/api/v1/plan-invitations/{code}/accept`|
|`PlanImportController.java`|70|GET|`/api/v1/plans/{id}/origin`|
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
|`ReminderController.java`|194|DELETE|`/api/v1/reminders/plans/{planId}`|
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
|`CareRequestPlanShareTests.java`|31|31|0|0|0|
|`CrossWeekReplayTests.java`|2|2|0|0|0|
|`DoctorApplicationTests.java`|2|2|0|0|0|
|`LowStockAlertTests.java`|15|15|0|0|0|
|`MedicineAdminAuthorizationTests.java`|3|3|0|0|0|
|`MedremindApplicationTests.java`|1|1|0|0|0|
|`MiniprogramAuthTests.java`|21|21|0|0|0|
|`MissedDoseAutoRecordTests.java`|12|12|0|0|0|
|`PasswordLoginThrottleTests.java`|4|4|0|0|0|
|`PasswordSessionTests.java`|5|5|0|0|0|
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
|合计|310|308|0|0|2|

### B.2 小程序脚本

- `scripts/test-ai-composer-ui.cjs`
- `scripts/test-ai-float.cjs`
- `scripts/test-ai-header-paragraph.cjs`
- `scripts/test-ai-profiles.cjs`
- `scripts/test-ai-widget.cjs`
- `scripts/test-announcements-month.cjs`
- `scripts/test-care-mode.cjs`（关怀模式新增）
- `scripts/test-care-handoff.cjs`
- `scripts/test-care-reminder-fixes.cjs`
- `scripts/test-care-reminders.cjs`
- `scripts/test-family-care-roles.cjs`
- `scripts/test-login-navigation.cjs`
- `scripts/test-plan-assistant-draft.cjs`
- `scripts/test-plan-list-entry.cjs`
- `scripts/test-plan-stock.cjs`
- `scripts/test-profile-create.cjs`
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

# 微信小程序端（普通用户 / 家属）

家庭用药智能问答提醒系统的移动客户端。原生小程序（WXML / WXSS / JS），直接调用现有 Spring Boot 接口（开发者工具默认 `http://127.0.0.1:8080/api/v1`，真机默认电脑局域网地址，见 `utils/config.js`），不复制业务逻辑。

## 页面

| 页面 | 路径 | 说明 |
|---|---|---|
| 首页 | `pages/home/home` | 今日待服药、下一次提醒、快捷入口 |
| 用药提醒 | `pages/reminders/reminders` | 顶部蓝色「当前用药档案 / 今日待服药·今日共」概览 + 八宫格功能入口（切换档案、录入计划、服药记录、日历、家庭计划码、提醒方式、调整计划、过往计划）；其中「添加 / 录入用药计划」切到 AI 页的计划录入助手，其余进独立页面。下方按待服药 / 已确认 / 漏服 / 全部筛选服药清单。宫格与列表都在滚动内容里，底部自定义标签栏始终可见 |
| 新建提醒 | `pages/reminder-create/reminder-create` | 选药品（支持扫码）、剂量、库存数量、有效期、服药时间与周期，提交前显示相互作用风险提示 |
| 提醒详情 | `pages/reminder-detail/reminder-detail` | 确认服药（仅本日且距提醒时间点前 2 小时内可见）、延后 30 分钟、标记漏服；已漏服剂次可补记 |
| 服药记录 | `pages/records/records` | 只追加的事实记录 |
| 用药统计 | `pages/statistics/statistics` | 按时服药率、漏服次数、消耗与剩余量、预计耗尽时间、有效期 30 天预警；CSV 报告在 Web 端下载 |
| 服药周期 | `pages/calendar/calendar` | 顶部「当前用药档案 / 切换档案」；月历网格、月份切换、当日剂次明细、本月依从率；「本月涉及的用药计划」卡片（彩色圆点、起止周期、来源/待服提示、每条都有「管理」），点卡片可让日历只高亮该计划；同名同周期计划合并为一条；点「管理」原地弹出动作窗（改时间 / 调周期 / 改药品 / **暂停提醒或恢复** / **停止计划**），停止文案明确「保留历史、可在过往计划查看」 |
| 提醒方式 | `pages/channels/channels` | 页面/站内消息、日历订阅、语音播报、短信四种渠道说明；手机号验证、短信开关、最近投递记录 |
| 调整计划 | `pages/plans/plans` | 在服计划聚合列表，支持改服药时间点、改持续/间隔天数、**暂停提醒 / 恢复提醒**、停止计划；暂停可逆（作废未来待服剂次，恢复时重算排期），停止为软删除不可恢复但历史记录保留 |
| 我的用药计划 | `pages/plan-list/plan-list` | 计划录入助手的「计划列表」入口：当前档案全部未删除计划，按全部 / 提醒中 / 未启用 / 已暂停 / 已结束筛选；卡片标明状态、用法用量、服药时间与起止；**未启用计划可一键「开启用药提醒」，已暂停可恢复**；空态直接引导去录入 |
| 过往计划 | `pages/plan-history/plan-history` | 已结束 / 已停止 / **已暂停** / 已删除计划的状态筛选、药名搜索、分页与详情溯源（含授权的服药记录）；已暂停计划可在详情里直接「恢复提醒」 |
| 接收计划 | `pages/plan-code/plan-code` | 输入计划码 → 核对 → 选档案 → 接收 |
| 智能问答 | `pages/ai/ai` | 带来源引用的受控问答；历史对话抽屉、拍照识图、按住说话（语音转文字后核对再发送）。顶部「智能问答 / 计划录入助手」在本页内切换，不跳新页面 |
| 计划录入助手（组件） | `components/plan-assistant/plan-assistant` | AI 页内的第二种模式：六种录入方式（语音、药盒/药袋、纸质扫描、电子截图、长文本、表单填写）→ 模型提取草稿 → 逐项核对 → 保存到本人提醒或生成家庭计划码；草稿卡支持从药品目录选药、扫码匹配药名、服药时间与持续天数/间隔的快捷项，库存与有效期折叠在选填区（库存按「每盒/袋规格 × 盒/袋数」自动算合计，统计只认最小单位总数）；**保存前可勾选「保存用药计划并立即开启用药提醒」，不勾选则只保存计划、不发送提醒；保存成功后表单清空并显示本次结果卡（药品与状态），可直达「我的用药计划」开启提醒**；「我的草稿」入口可列出未确认草稿、继续编辑或删除（删除会清空服务端原文与图片），草稿不确认就不会排提醒；内容在标签栏上方滚动，底部标签按钮始终可见 |
| 我的 | `pages/profile/profile` | 当前档案、角色、常用入口 |
| 用药档案 | `pages/profiles/profiles` | 蓝色说明条 + 档案卡片（名称、当前档案标记、可用状态、出生日期/紧急联系人/创建原因、设为当前档案/查看详情）+ 固定底部「＋ 新建用药档案」（跳独立页）；点卡片进详情，切换档案只走按钮 |
| 新建档案 | `pages/profile-create/profile-create` | 黄色警示条 + 四组表单：档案信息（类型选择弹层、名称、出生日期）、健康信息（病史 / 过敏史，各带 0/1000 计数）、紧急联系人（姓名、掩码联系方式）、审计信息（创建原因 + 0/300 计数）；档案名称与创建原因必填，创建成功后自动切换并返回列表 |
| 档案详情 | `pages/profile-detail/profile-detail` | 蓝色档案头部（类型/姓名/本人档案·年龄）+ 白卡（状态、出生日期与年龄、病史、过敏史、紧急联系人、联系方式、创建原因）+ 当前档案/添加提醒/编辑档案；下方「该档案的用药入口」三条（用药提醒、服药记录、录入用药计划）；编辑为底部弹层，只渲染服务端 `editableFields` 允许的字段 |
| 家庭照护 | `pages/family/family` | 生成邀请码、接受邀请、查看授权项、撤销授权 |
| 登录 | `pages/login/login` | 品牌化登录卡片（Logo + 标语 + 账号/密码 + 记住用户名 + 忘记密码指引）、注册新账号弹层、演示账号一键填充 |

小程序是毕设唯一的用户与家属客户端：注册、建档、改密、邀请家属都能在小程序内完成。Web 端仅保留管理员后台（`/admin/login` 与 `/admin/**`），用户业务页面已全部移除。

「我的 → 漏服提醒设置」可调整两个阈值：**漏服预警**（默认原定时间 + 30 分钟，只发通知不改状态）与**自动标记漏服**（默认 + 60 分钟，落 `MISSED` 并追加系统记录，含今天、标记后仍可补记且原记录保留）。两者均可在 5~1440 分钟内按用户级自定义，且自动标记必须晚于预警；自动标记按档案负责人（本人 / 主要联系人）的设置执行，预警按你本人的设置发送给你，判定起点为谱系根的原定时间（延后不重置窗口）。

## 打开方式

1. 打开微信开发者工具，微信扫码登录。
2. 「导入项目」，目录选择本文件夹 `miniprogram`。
3. AppID 已填为 `wx1d36a3c5af56c0c1`（`project.config.json`），直接打开即可。
4. 工程已设置 `urlCheck: false`，本地接口可直接访问。

后端需先运行在 `8080`（见项目根目录 README）。

## 真机预览（手机）

手机不能用 `127.0.0.1`，那指向手机自己。步骤：

1. 手机与电脑连**同一个 Wi-Fi**（手机开移动数据不行）。
2. 电脑查局域网 IP：`ipconfig`，例如 `192.168.138.58`，与 `utils/config.js` 的 `LAN_BASE_URL` 保持一致。**开发者工具不需要改**：`getBaseUrl()` 检测到 `platform === 'devtools'` 会自动走 `127.0.0.1`；只有真机预览才用局域网地址。
3. 放行防火墙：双击项目根目录的 `放行后端端口.cmd`（会请求管理员权限），或手动在「Windows Defender 防火墙 → 高级设置 → 入站规则」放行 TCP 8080。
4. 手机浏览器先验证：打开 `http://192.168.138.58:8080/api/v1/medicines`，看到 401 / 未授权的 JSON 响应即表示后端可达；也可用 `http://192.168.138.58:8080/actuator/health` 检查，返回 `{"status":"UP"}` 即后端正常。
   > 若真机报 `request:fail fail:time out`（`errno: 5`），九成是这里写死的 IP 已随换网/DHCP 变化：先在电脑上 `curl http://<当前IP>:8080/actuator/health` 确认新 IP 可达，再改 `utils/config.js` 的 `LAN_BASE_URL` 并重新编译预览。旧 IP 会写进 `STALE_HOSTS` 自动丢弃。
5. 开发者工具「预览」生成二维码，手机扫码；进入后点右上角「…」→「打开调试」，否则小程序会拦截 http 明文请求。

换网络后 IP 变化，只需改 `utils/config.js` 一行；答辩现场建议提前确认 IP 并重新生成预览码。

## 演示账号（虚构数据）

| 账号 | 密码 | 角色 |
|---|---|---|
| `demo` | `demo1234` | 普通用户（已建档，含今日提醒） |
| `guardian` | `guardian1234` | 家属（已通过邀请码获得 `demo` 的照护授权） |

管理员不使用小程序，请从 Web 管理后台登录。

## 与 Web 端的分工

- **小程序**：普通用户与家属的主要入口，覆盖注册、建档、提醒、记录、计划码、问答、家庭照护授权与修改密码。
- **Web 端**：只有管理员后台 `/admin/login` 与 `/admin/**`（用户管理、安全告警、审计日志），不提供任何用户端页面。

## 调试器 Console 提示说明

基础库 3.18.1 下打开调试器，Console 里可能出现下列提示，性质与处理如下：

| 提示 | 性质 | 处理 |
| --- | --- | --- |
| `无效的 app.json permission["scope.record"]`（两条） | 配置错误，**已修复** | `app.json` 的 `permission` 只支持 `scope.userLocation`，录音不属于该字段。已删除整段配置；麦克风改由 `utils/audio.js` 运行时 `wx.authorize({ scope: 'scope.record' })` 申请，用途在自定义弹窗中说明。 |
| `The resource http://127.0.0.1:43336/__dev__/WAAutoService.js ... was preloaded using link preload but not used ...`（另有 `WAServiceMainContext.js` 一条） | 微信开发者工具自身的 Chromium 预加载提示 | `127.0.0.1:43336` 是工具内部调试服务，与项目代码无关，忽略即可，真机/上传后不会出现。 |
| `配置中关闭合法域名、web-view（业务域名）、TLS 版本以及 HTTPS 证书检查` / `工具未校验合法域名、web-view（业务域名）、TLS 版本以及 HTTPS 证书` | 开发配置提醒，不是报错 | 由 `project.config.json` / `project.private.config.json` 的 `urlCheck: false` 引起，是联调本地 `http://127.0.0.1:8080` 后端的必要设置。**上线前**必须在小程序管理后台配置 HTTPS 的 request / uploadFile / downloadFile 合法域名（TLS 1.2+、有效证书），并关闭「不校验合法域名」后再自测。 |
| `[system] Subpackages: N/A` / `[system] LazyCodeLoading: false` | 系统信息 | 表示未启用分包、未开启按需注入；本项目主包体积较小，暂不需要分包。 |

移除 `permission` 后，前两条警告消失；其余提示都来自工具本身或开发期设置，不影响功能与答辩演示。

## 注意

- 小程序不保存明文密码，令牌存于 `wx.setStorageSync`，401 时自动回到登录页。
- 所有越权校验都在后端；前端只负责展示服务端下发的可访问范围。
- 真机预览的地址、防火墙与调试模式见上文「真机预览（手机）」；开发者工具内调试可用 `127.0.0.1`（改 `utils/config.js`）。
- 八宫格里「日历 / 提醒方式 / 调整计划 / 过往计划」四个页面主要复用后端既有接口（`/reminders/calendar`、`/reminder-channels`、`/reminders/plans/*`、`/reminders/plan-history`）。V29 新增 `POST /reminders/plans/{id}/pause` 与 `/resume` 支撑暂停/恢复，新增 `GET /plan-imports`、`GET /plan-imports/{id}`、`DELETE /plan-imports/{id}` 支撑草稿恢复与删除；V30 新增 `reminder_enabled`、`POST /reminders/plans/{id}/enable` 与 `plan-history?status=PLANS|ACTIVE|DISABLED`，支撑「先保存计划、稍后开启提醒」以及独立的「我的用药计划」列表。概览的「今日待服 / 今日共」按延后谱系归并且终态优先，与日历、统计口径一致。
- ICS 日历文件带登录态，只在 Web 端「提醒渠道」页下载；小程序不导出订阅链接，避免令牌泄露。短信需真实网关（未配置时设置页会明确提示），语音播报受设备与页面是否打开限制。
- 真机使用前需在小程序后台声明麦克风、相册/相机隐私用途，并在 request / uploadFile / downloadFile 合法域名中配置后端地址。
- 服药周期页的「本月涉及的用药计划」与 Web 端 `ReminderCalendarView.vue` 同源：周期文案由 `startDate + durationDays + intervalDays` 生成（隔日写「隔日」不写「每 2 天」），提示文案按 `deleted / canEdit / pendingCount / sourceLabel` 四分支；点整条卡片筛选日历标记（其余淡化而非隐藏），当日明细同步过滤，「显示全部计划」可还原。
- **同一计划只显示一条**：后端 `planIds` 已 `distinct()`，但「删掉重建」会产生同名同周期的多个计划（一条已删除只留历史剂次、一条在服）。按「药名 + 起始日 + 持续天数 + 服药间隔」归并，在服且可编辑的优先，`pendingCount` 按组累计，组内全部 `planId` 一起参与日历标记与当日明细联动（合并展示不丢历史标记）；同名但周期不同的两次处方不合并。提交改动后选中组若已不存在会自动清掉筛选。
- **管理按钮原地弹窗，不跳页**：每条卡片都有「管理」；可编辑时弹出底部 action sheet，标题为「管理「药名」」，四项文案与 Web 端 `PLAN_ACTIONS` 逐字一致（修改服药时间 / 调整用药周期 / 修改药品 / 删除计划），再加「取消」；分别接 `PUT /reminders/plans/{id}`、`/cycle`、`/medicine` 与 `DELETE /reminders/plans/{id}`，成功后重载日历（改动可能跨月）。不可编辑时不打开弹窗，改为把服务端 `blockReason` 或「计划已删除」说清楚。
- **三个二级表单与 Web 端组件同源**：「修改服药时间与用法用量」对齐 `ReminderPlanSheet.vue`（药品只读、用法用量、`每日次数` 步进器 1~4 自动增删时间点、逐行 `<picker mode="time">`、添加服药时间、橙色提示框）；「调整用药周期」对齐 `ReminderPeriodSheet.vue`（药品 / 开始日期只读、`持续天数` 与 `服药间隔` 步进器、保存前的周期预览与影响说明）；「修改药品」对齐 `MedicinePicker.vue`（目录只拉一次 + 本地搜索、说明书版本副标题、特殊药品红标签，点选即提交，无需再点保存）。删除计划走二次确认，正文说明「已记录的事实不会被删除」，按钮为「取消 / 确认」。校验口径：时间点 `HH:mm`、次数 1~4（不排序，保持位置对应），持续 1~365 天、间隔 1~30 天；特殊管理药品不允许在客户端选用（最终仍由服务端把关）。表单用 flex 三段布局，小屏上内容区滚动而「取消 / 保存」始终固定在底部。
- 顶部「切换档案」跳 `pages/profiles`，选完返回后 `onShow` 重新取档案名与日历；请求带序号，旧响应不会覆盖新档案。`pages/plans` 仍保留独立入口，可从提醒页宫格进入。
- 页面逻辑回归：`node .tmp/test-reminder-shortcuts.js`（35 项，覆盖宫格路由、日历、计划聚合、历史溯源与渠道校验）；`node .tmp/test-tabbar-sync.js`（9 项，自定义 tabBar 高亮自同步）；`node .tmp/test-calendar-plans.js`（27 项，档案切换、计划文案、筛选、管理弹窗）；`node .tmp/test-calendar-manage.js`（54 项，去重与组内联动、步进器/时间选择/周期预览/点选换药、五个动作落接口、暂停/恢复确认框与接口调用、提交刷新）；`node .tmp/test-profile-pages.js`（49 项，档案列表文案与切换、新建页类型/日期/健康信息计数/必填校验与八字段提交、详情年龄与权限、编辑只提交授权字段、无变化提示、三个用药入口跳转）；`node .tmp/test-plan-assistant-component.js`（15 项，档案加载、提取拦截、时间 chips 与派生状态、疗程与间隔、目录选药回填、库存规格×盒数合计、数量单位点选、有效期提交、勾选立即开启提醒、图片与家人模式、我的草稿列表/恢复/删除）；`node .tmp/test-plan-list.js`（6 项，计划状态装饰、页签筛选、开启未启用计划、恢复暂停计划、加载更多、空态引导）；`node .tmp/test-reminder-create-stock.js`（9 项，新建提醒页规格×盒数合计、缺项拦截与单位同步）；`node .tmp/verify-calendar-layout.js`（Edge 量测计划卡片版式）；`node .tmp/verify-manage-forms.js`（Edge dump-dom 量测三个二级弹窗 24 项版式）；`node .tmp/verify-profile-pages.js`（量测档案列表/详情/编辑弹层/新建页 40 项版式）；静态校验：`node .tmp/check-miniprogram.js`。弹窗预览：`node .tmp/build-manage-preview.js`（`.tmp/manage-sheet/` 六张图，其中 `03-times` / `04-cycle` / `05-medicine` 对应三个新弹窗）；档案页预览：`node .tmp/build-profile-pages-preview.js`（`.tmp/profile-redesign/` 六张图，`05-create` / `06-create-type` 为新建页与类型弹层）；录入助手预览：`node .tmp/build-plan-assistant-preview.js`（`.tmp/plan-assistant-redesign/` 两张图：草稿核对卡与药品目录弹层）。

## 模拟器出现「空白页 / 标签高亮不跟着切」的排查

`app.json` 改动（新增页面、改 tabBar 配置）后，微信开发者工具可能仍用旧的编译产物，表现为页面只剩导航栏和底部标签栏、中间全灰，且标签高亮停在首页。处理顺序：

1. 点「编译」重新构建；不行就「工具 → 清除缓存 → 清除全部」后再编译。
2. 看 Console 有没有红色报错（尤其是 `Page is not defined`、`module not found`、WXML 编译错误），报错信息比截图更能定位。
3. 确认编译模式的启动页面是 `pages/home/home`，且已登录（未登录会跳登录页）。
4. 确认后端 8080 在跑、`utils/config.js` 的 IP 与当前局域网一致；后端不可达时「我的」页会显示带地址的错误卡片和「重新加载」按钮，功能入口仍可用。

代码侧已做的防御：移除 `lazyCodeLoading: "requiredComponents"`（按需注入与自定义 tabBar 的已知兼容问题）；`custom-tab-bar` 自己按 `getCurrentPages()` 同步高亮，不再只依赖各页面 `onShow` 里 `getTabBar()` 的时机；`pages/profile` 用 `user: {}` 初始化、加载失败留可见兜底、切回时恢复 `hidden:false`。静态预览参考 `.tmp/profile-check/01-normal.png`（正常态）与 `02-backend-error.png`（后端不可达态）。

# Step 1 REST API 清单

> 现状说明（2026-11）：客户端已按开题报告统一为**普通用户 + 家属照护授权 + 管理员**三角色。医生、审核医生角色与资质申请、医嘱、机构、特殊药品证明入口已随迁移 `V27__retire_doctor_role.sql` **全部下线，访问返回 404**；下列 `/doctor/**`、`/prescriptions/**`、`/admin/doctor-reviews/**`、`/admin/institutions/**`、`/admin/special-medicine-requests/**` 仅作为历史契约存档，不属于当前可用接口。

约定：接口前缀 `/api/v1`；写接口必须鉴权、校验权限、记录审计；错误响应统一为 `{code, message, traceId, details}`。

## 认证与当前身份

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/auth/register` | 注册普通用户 |
| POST | `/auth/login` | 登录并签发 JWT |
| POST | `/auth/logout` | 注销当前会话 |
| GET | `/me` | 获取当前账号和可切换档案 |
| POST | `/me/current-profile` | 切换当前用药档案并重新鉴权 |

## 机构与医生资质

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/doctor/applications` | 提交医生资质申请，`applyRole` 为 `DOCTOR`（普通医生）或 `REVIEW_DOCTOR`（审核医生） |
| GET | `/doctor/profile` | 查看本人医生档案（含申请身份与机构绑定） |
| GET | `/institutions` | 资质申请页可选的启用机构 |
| POST | `/admin/doctor-reviews/{id}/approve` | 管理员通过资质，并把对应身份写入账号角色 |
| POST | `/admin/doctor-reviews/{id}/reject` | 管理员驳回资质 |
| POST | `/admin/institutions` | 创建/维护机构 |
| GET | `/admin/doctor-reviews` | 查询待审核资质 |

资质申请的两种身份互斥：一份申请处于 `PENDING` 或 `APPROVED` 时，另一份会被拒绝（`DOCTOR_APPLY_ROLE_CONFLICT`，409）；只有被驳回后才能改申请另一身份。规则由后端判定，前端锁住身份选择只是交互体验。

执业证号按角色下发：`GET /admin/doctor-reviews` 返回完整 `credentialNumber`（审核要核对证号本身），申请人与档案接口只返回 `credentialNumberMasked`。待审申请不返回历史审核意见与审核时间——驳回后重新提交会复用同一份资料，旧意见不得跟随新申请。

资质驳回只作用于申请人这份材料，不改机构绑定：机构绑定在资质通过时置为 `APPROVED`，驳回后保持 `PENDING`。机构是在册资源，不是审核对象，资质页的机构列表也不展示审核结果标签。

## 站内消息

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/notifications` | 本人消息列表与未读数 |
| POST | `/notifications/{id}/read` | 标记单条已读（幂等） |
| POST | `/notifications/read-all` | 全部标记已读 |

资质审核消息的 `link` 指向下一步该去的地方，两种结论不同：驳回 → `/doctor/apply`（先看驳回理由，再改资料重新提交），通过 → `/doctor/profile`（核对有效期与机构绑定）。申请页的「当前资质状态」卡再进入 `/doctor/profile`。

消息只由服务端在业务动作发生时写入（资质审批、证明复核、家庭邀请的接受/拒绝），没有对客户端开放的发消息接口。

## 医患与家庭照护

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/patient-doctor-requests` | 患者发起医患关系申请 |
| POST | `/patient-doctor-requests/{id}/confirm` | 医生确认申请 |
| POST | `/family/invitations` | 创建家庭邀请 |
| POST | `/family/invitations/claim` | **被邀请人**凭 `invitationCode` 认领（落到本人名下，状态仍 `PENDING`；认领 ≠ 同意） |
| POST | `/family/invitations/{id}/accept` | **被邀请人**确认或拒绝邀请（`decision='REJECTED'` 为拒绝） |
| DELETE | `/family/invitations/{id}` | **发起人**撤销自己发出的邀请（仅 PENDING 可撤销，状态置 `REVOKED`） |
| PUT | `/family/relations/{id}/authorizations` | 设置细粒度照护权限 |
| POST | `/medication-profiles` | 创建用药档案 |
| GET | `/medication-profiles` | 查询当前账号可访问档案 |
| PUT | `/medication-profiles/{id}` | 修改档案：字段**缺省或 `null` 表示本次不改**，**空串表示清空**（清空病史/过敏史必须传 `""`，传 `null` 会被当成“没提交”） |

## 药品、医嘱与特殊药品

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/medicines` | 查询管理员发布的药品 |
| POST | `/admin/medicine-categories` | 维护分类版本 |
| POST | `/prescriptions` | 医生创建医嘱草稿 |
| POST | `/prescriptions/{id}/submit` | 提交审核 |
| POST | `/prescriptions/{id}/approve` | 审核医生通过 |
| POST | `/prescriptions/{id}/reject` | 审核医生驳回 |
| POST | `/prescriptions/{id}/versions` | 创建新版本 |
| POST | `/special-medicine-requests` | 监护人提交证明申请 |
| POST | `/admin/special-medicine-requests/{id}/review` | 管理员复核证明 |

## 提醒、服药与告警

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/reminders/otc` | 创建本人/授权监护人 OTC 提醒 |
| GET | `/reminders` | 查询当前档案提醒 |
| GET | `/reminders/calendar` | 按月汇总服药日历；`missedMinutes` 为本机漏服判定时长（5~1440，缺省 60）；计划卡带 `paused` 标记 |
| POST | `/reminders/{id}/actions` | 已服、漏服、跳过、延后、部分服用 |
| PUT | `/reminders/plans/{planId}` | 修改服药时间点（可同时改剂量），未来排期随之重算 |
| PUT | `/reminders/plans/{planId}/cycle` | 调整周期（持续天数 / 间隔天数），排期随之重算 |
| PUT | `/reminders/plans/{planId}/medicine` | 更正药品 |
| POST | `/reminders/plans/{planId}/pause` | **暂停提醒**（`V29`）：置 `paused_at`，作废未来的待服剂次，返回 `cancelledTasks`；已过时刻未确认的剂次保留，暂停不能当作逃避补记的开关 |
| POST | `/reminders/plans/{planId}/resume` | **恢复提醒**（`V29`）：清暂停标记，按 `schedule_rule` 的时间点重算排期（读不到才退回任务反推），返回 `{added, restored, skippedDuringPause}`；暂停期间错过的剂次记为「跳过」而非漏服 |
| POST | `/reminders/plans/{planId}/enable` | **开启未启用的计划**（`V30`）：按 `schedule_rule` 排期，已过去的时刻记为跳过；重复开启返回 409，疗程已结束返回 409 |
| GET | `/reminders/plan-history` | 计划列表：`profileId` 必填，`status` 取 `PLANS`（未删除全集）/ `ACTIVE`（提醒中）/ `DISABLED`（未启用）/ `PAUSED` / `ENDED` / `STOPPED` / `DELETED` / `ALL`（历史）；返回 `reminderEnabled` 与 `historyStatus` |
| DELETE | `/reminders/plans/{planId}` | **停止计划**（软删除，不可恢复）：作废待服剂次、保留已发生的服药记录 |
| GET | `/medication-records` | 查询不可变服药记录 |
| GET | `/admin/alarms` | 管理员查询告警 |
| POST | `/admin/alarms/{id}/actions` | 处置、关闭、误报或升级告警 |
| GET | `/admin/audit-logs` | 管理员查询审计留痕（操作人、动作、对象、结果） |

**档案 / 计划 / 提醒 / 记录四层关系**：档案（`medication_profiles`）是「谁的容器」，计划（`medication_plans`）是「怎么吃的规则」（药名、用量、时刻、周期、库存），提醒任务（`reminder_tasks`）是规则按日期实例化的「哪天哪刻叫你」，服药记录是不可变的确认事实。提醒永远从计划派生——`uk_plan_schedule(plan_id, scheduled_at)` 唯一键保证同一计划同一时刻只有一条任务。改计划时通过 `reconcile` 重算未来排期，已发生的记录一律不动。

**计划四态（ACTIVE / DISABLED / PAUSED / STOPPED）**：`reminder_enabled=0` 表示「已保存但未启用提醒」，此时不生成任何 `reminder_tasks`，用 `POST /enable` 开启；`paused_at` 非空且未软删除为 `PAUSED`（可逆，`/resume`）；`deleted_at` 非空为 `STOPPED`（不可逆，只留历史）；其余为 `ACTIVE`。过期计划统一显示为 `ENDED`，即使它从未开启过提醒——过期的计划不能再被开启，留在「未启用」里只会误导。暂停与停止都只作废**未来待服**剂次，区别在于能否恢复、以及暂停期间错过的剂次记为「跳过」而非「漏服」。`POST /pause` 对未启用计划返回 409；未暂停计划 `/resume`、已启用计划 `/enable` 同样返回 409。

日历对**过去日期**上超过 `missedMinutes` 仍未确认的剂次按 `MISSED` 统计：漏服不只在用户点「标记漏服」时才成立。读取接口不写记录，数据库里的任务仍是 `PENDING`；今天的剂次保持待服，留给本日内补记，是否自动落成记录由「超时自动记录漏服」开关决定。**延后谱系按一个剂次归并，且终态优先**：一剂「延后后已服用」的药记为 `COMPLETED`，不会被算成延后或漏服。

## 用药计划录入助手

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/plan-imports/extract` | multipart：`file` + `profileId` / `familyMode` / `sourceType` / `text` / `consent`，用于药盒、纸质、截图等**带图**资料 |
| POST | `/plan-imports/extract-text` | JSON：同上但无文件，用于语音转写后的文本或长文本粘贴 |
| POST | `/plan-imports/manual` | 表单填写：不识别，直接按手填内容建草稿 |
| GET | `/plan-imports` | **我的待核对草稿**：返回 `DraftSummary[]`（id / sourceType / purpose / profileId / createdAt / summary / candidateCount / imageAvailable），只列本人的 `PENDING` 计划类草稿，按时间倒序最多 20 条 |
| GET | `/plan-imports/{id}` | 取回完整草稿（`originalText` / `candidates` / `model` / `imageAvailable`），用于「继续编辑」；只允许本人的 `PENDING` 草稿 |
| POST | `/plan-imports/{id}/confirm` | 人工核对后确认：`confirmed` 必须为 true，逐项提交 `plans`；`startReminder` 缺省按 true（立即开启提醒），显式传 false 则只保存计划、不生成提醒任务，可在计划列表用 `/enable` 开启；本人模式建计划，家人模式返回家庭计划码 |
| DELETE | `/plan-imports/{id}` | **丢弃草稿**：置 `DISCARDED` 并清空原文与图片，返回 `{id, status, imageCleared}` |
| GET | `/plan-sources/{id}/image` | 读取草稿关联的原始图片（仅本人，不缓存） |

`sourceType` 白名单：`VOICE`、`LONG_TEXT`、`DRUG_PACKAGE`、`PAPER`、`SCREENSHOT`（`MANUAL` 只走 `/manual`）。两种入口的规则差异只在传输层——纯文本没有文件，硬拼 multipart 容易在客户端出错，因此单独给一个 JSON 端点；服务端复用同一套 `extract` 逻辑，鉴权、频次限制（每人每小时 30 次）、审计完全一致。

**草稿生命周期（`V29`）**：`plan_imports.status` 取 `PENDING`（默认）→ `CONFIRMED`（确认生成计划）/ `DISCARDED`（用户主动丢弃或 7 天超时清理）。设计要点：

- **可以不立即应用**：草稿建好后不会自动排提醒，只有 `confirm` 才创建计划；中途离开小程序可随时通过 `GET /plan-imports` 回到「我的草稿」继续编辑或删除。
- **保存与开启提醒是两件事（`V30`）**：`confirm` 可带 `startReminder=false`，计划以 `reminder_enabled=0` 落库且不产生剂次；用户在「我的用药计划」里点「开启用药提醒」后才按 `schedule_rule` 排期。老客户端不传该字段时仍按立即开启处理。
- **丢弃不删行**：审计需要保留「谁在何时放弃了哪份资料」，但原文与原始图片属于个人健康信息，必须一并清空（脱敏留行）；`CREDENTIAL` 认证材料不走清理，避免破坏审核取证链。
- **状态不可逆**：`DISCARDED` 草稿的详情与 `confirm` 都返回 404，不能复活；`CONFIRMED` 草稿的 `confirm` 幂等返回同一批 `planId`，不会重复建计划；对已确认草稿再 `DELETE`/`GET` 返回 409。
- **自动清理**：Quartz `planImportCleanupJob` 每天把超过 7 天仍未确认的 `PENDING` 草稿批量置为 `DISCARDED` 并脱敏，避免含 `MEDIUMBLOB` 原图的孤儿草稿永久留库。

草稿只作为识别结果：`candidates` 里缺失的时刻、间隔会留空并写进 `uncertainties`，必须由用户补齐后才能确认。本人计划只允许落在他自己的 `SELF` 档案；为他人建立必须走家人模式生成计划码，不直接写对方档案。

`plans[]` 除药名、用法用量、时刻、开始日期与疗程外，还可选 `doseAmount` / `doseUnit` / `totalQuantity` / `quantityUnit` / `expiryDate`，与 `POST /reminders/otc` 同口径：只有登记了 `totalQuantity` 才计算剩余量（初始剩余 = 总数），不填就不估算耗尽天数；有效期只校验格式与真实日期，允许补录已过期的药（由统计页的到期预警处理）。小程序库存区按「每盒（袋）规格 × 盒（袋）数」自动换算成最小单位合计后提交，服务端只保存合计与单位，不把「2 盒」当成 2 片扣减。

## 受控 AI 问答

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/ai/ask` | 后端鉴权、检索、最小化上下文后调用适配器；`imageId` 可选（带图提问） |
| POST | `/ai/images` | 上传随问随传的图片（multipart `file`，≤6MB 的 JPG/PNG/WEBP），返回 `imageId` |
| GET | `/ai/images/{id}` | 读取图片字节（仅本人，24 小时内有效；越权/过期统一 410） |
| POST | `/ai/transcriptions` | 语音转文字（multipart `file`，16 位 PCM WAV 或 Ogg Opus，≤8MB/120 秒）；返回 `{text, durationMs}`，由用户核对后再走 `/ai/ask` |
| GET | `/ai/conversations` | 本人历史对话列表（置顶优先，标题取自定义名称或首条提问） |
| GET | `/ai/conversations/{id}` | 查询当前用户有权查看的对话；用户消息带 `imageId` |
| POST | `/ai/conversations/{id}/rename` | 编辑对话名称（仅本人） |
| POST | `/ai/conversations/{id}/pin` | 置顶 / 取消置顶（仅本人） |
| POST | `/ai/conversations/delete` | 批量物理删除本人对话及其消息、引用与不再被引用的图片 |
| POST | `/ai/suggestions/{id}/apply` | 用户确认后进入普通提醒表单，不由模型写库 |

图片问答的边界：提问可以只带图不说话（服务端补默认问法），但**必须配置 `AI_VISION_MODEL`（如 `deepseek-flash`）才可用**；未配置时返回 `refusal=IMAGE_NOT_CONFIGURED` 的拒答，不会拿文本模型硬答图片。视觉回答仍受同一套安全约束：只解读图片里明确可见的文字并与授权资料对照，不做诊断与剂量建议。图片独立存 `ai_images` 表，删除对话时一并清理；账号注销时全部删除。

## 药品知识补充：扫码与相互作用

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/medicines/barcode/{code}` | 按条码查药品目录，返回 `{found, medicine}`；未收录时前端转手动选药 |
| GET | `/medicines/interactions` | 按当前档案（`profileId` 可选）检查在服药品两两相互作用与过敏冲突 |
| GET | `/medicines/{id}/interactions` | 药品详情：该药在本地知识库中的相互作用条目（带来源标题/版本） |

相互作用与过敏条目来自 `medicine_interactions` / `medicine_allergens`（教学摘录），每条带 `source_title` + `source_version` 可核对；**未检索到不等于可以同服**，提示语要求用户与医生/药师核对。`/medicines/interactions` 走档案维度权限校验。

## 用药统计与报告导出

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/statistics` | `profileId` / `from` / `to` / `missedMinutes` 可选；返回按时服药率、漏服/跳过次数、每计划消耗、剩余量、预计可用天数与口径说明 |
| GET | `/statistics/expiring` | `profileId` / `days`（默认 30）可选；返回距有效期不足 N 天且仍有存量的计划 |
| GET | `/statistics/export` | 同 `/statistics` 参数，导出 UTF-8 BOM 的 CSV（`Content-Disposition` 用 `filename*=UTF-8''`） |

统计口径：按时服药率 = 已服 ÷（已服 + 漏服），跳过与待确认不进分母；延后谱系按一个剂次归并；**未登记库存不显示为 0**，也不估算耗尽天数。三个接口都按档案重新调用 `requirePermission(user, target, "VIEW_REMINDERS")`，家属只能看被授权档案。CSV 附「未登记不代表未服药」免责声明；Web 用户端页面已移除，报告导出能力待补到小程序端。


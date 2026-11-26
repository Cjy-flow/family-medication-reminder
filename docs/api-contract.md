# Step 1 REST API 清单

> 现状说明（2026-11）：客户端已按开题报告统一为**普通用户 + 家属照护授权 + 管理员**三角色，**不再暴露医生、审核医生、机构与特殊药品证明入口**。下列 `/doctor/**`、`/prescriptions/**`、`/admin/doctor-reviews/**`、`/admin/institutions/**`、`/admin/special-medicine-requests/**` 为后端历史接口，仅保留兼容与历史数据读取，不属于当前客户端契约。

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
| GET | `/reminders/calendar` | 按月汇总服药日历；`missedMinutes` 为本机漏服判定时长（5~1440，缺省 60） |
| POST | `/reminders/{id}/actions` | 已服、漏服、跳过、延后、部分服用 |
| GET | `/medication-records` | 查询不可变服药记录 |

日历对**过去日期**上超过 `missedMinutes` 仍未确认的剂次按 `MISSED` 统计：漏服不只在用户点「标记漏服」时才成立。读取接口不写记录，数据库里的任务仍是 `PENDING`；今天的剂次保持待服，留给本日内补记，是否自动落成记录由「超时自动记录漏服」开关决定。
| GET | `/admin/alarms` | 管理员查询告警 |
| POST | `/admin/alarms/{id}/actions` | 处置、关闭、误报或升级告警 |
| GET | `/admin/audit-logs` | 管理员查询审计留痕（操作人、动作、对象、结果） |

## 受控 AI 问答

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/ai/ask` | 后端鉴权、检索、最小化上下文后调用适配器；`imageId` 可选（带图提问） |
| POST | `/ai/images` | 上传随问随传的图片（multipart `file`，≤6MB 的 JPG/PNG/WEBP），返回 `imageId` |
| GET | `/ai/images/{id}` | 读取图片字节（仅本人，24 小时内有效；越权/过期统一 410） |
| GET | `/ai/conversations` | 本人历史对话列表（置顶优先，标题取自定义名称或首条提问） |
| GET | `/ai/conversations/{id}` | 查询当前用户有权查看的对话；用户消息带 `imageId` |
| POST | `/ai/conversations/{id}/rename` | 编辑对话名称（仅本人） |
| POST | `/ai/conversations/{id}/pin` | 置顶 / 取消置顶（仅本人） |
| POST | `/ai/conversations/delete` | 批量物理删除本人对话及其消息、引用与不再被引用的图片 |
| POST | `/ai/suggestions/{id}/apply` | 用户确认后进入普通提醒表单，不由模型写库 |

图片问答的边界：提问可以只带图不说话（服务端补默认问法），但**必须配置 `AI_VISION_MODEL`（如 `qwen-vl-plus`）才可用**；未配置时返回 `refusal=IMAGE_NOT_CONFIGURED` 的拒答，不会拿文本模型硬答图片。视觉回答仍受同一套安全约束：只解读图片里明确可见的文字并与授权资料对照，不做诊断与剂量建议。图片独立存 `ai_images` 表，删除对话时一并清理；账号注销时全部删除。


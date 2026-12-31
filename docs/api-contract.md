# Step 1 REST API 清单

> 现状说明（2026-12）：系统只保留**普通用户 + 家属照护授权 + 管理员**三角色，用户端为微信小程序、Web 端为管理后台。医生/审核医生角色、资质申请、医嘱、机构、特殊药品证明等功能已随 `V27__retire_doctor_role.sql` 下线，并由 `V31__drop_legacy_doctor_tables.sql`、`V32__remove_doctor_schema_and_add_plan_invitations.sql` 从接口、代码与数据库中彻底移除；相关数据表已不存在，本文只列当前可用接口。

约定：接口前缀 `/api/v1`；写接口必须鉴权、校验权限、记录审计；错误响应统一为 `{code, message, traceId, details}`。

**敏感字段存储**：手机号、病史、过敏史、计划录入原文（`original_text`）与剂量文本（`dosage_text`）在库内以 AES-256-GCM 密文保存，带 `v1:` 前缀；写入加密、读取展示前解密，对客户端透明。历史明文读取时原样返回，下一次写入自动转密文；单条解密失败按空值软失败，不影响整个列表。生产部署必须设置 `APP_CRYPTO_KEY`（至少 32 字符随机值或 Base64 编码的 32 字节密钥）。这些字段不做 `LIKE` 模糊检索，检索/匹配均在服务层解密后进行。

## 认证与当前身份

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/auth/admin/login` | 管理员用户名和密码登录，要求 ADMIN 角色 |
| POST | `/auth/logout` | 撤销当前令牌，204 后清理本机缓存，其他会话不受影响 |
| GET | `/me/account-closure` | 查询注销阻断原因、未解除关系及密码设置状态 |
| POST | `/me/close-account` | `currentPassword` 二次确认，事务内重新校验阻断条件，成功 204 |
| GET | `/me` | 获取当前账号、脱敏手机号、实名状态、是否已设密码（`hasPassword`）与可切换档案 |
| POST | `/me/current-profile` | 切换当前用药档案并重新鉴权 |
| POST | `/auth/sms/send` | 小程序发送短信验证码 `{phone, scene}`，`scene=LOGIN/REGISTER/BIND/SET_PASSWORD` |
| POST | `/auth/login/phone` | 已注册返回会话。新号码仅返回 `NEED_BIRTH`、`ticket`、`demo`、`verificationReady` 和提示。凭证 10 分钟有效，重新验码时轮换 |
| POST | `/auth/login/phone/password` | 已绑定手机号与已设置的密码登录，不自动开户 |
| POST | `/auth/password-reset/code` | 为已有会员的绑定手机号发送专用重设验证码 |
| POST | `/auth/password-reset/verify` | 验证手机号与短信验证码，返回 5 分钟有效的一次性凭证 |
| POST | `/auth/password-reset/complete` | 提交凭证及两次新密码，成功返回 204 并撤销旧会话 |
| POST | `/auth/register/phone` | 旧注册入口，消费 REGISTER 码后也仅返回短时凭证，已有账号返回 409 |
| POST | `/auth/registration/complete` | 匿名，提交 `ticket、birthDate`（YYYY-MM-DD）。8–13 岁另填 `guardianPhone`，查询时留空，撤回传 `withdraw=true`。正式核验还需 `realName、idCardNo、identityConsent` 和可信核验适配器。只有正式开户才返回登录会话 |
| GET | `/me/age` | 本人年龄阶段 kind、申请 state、引导 prompt、高龄阈值 threshold、模拟标志 demo 和核验可用状态 verificationReady |
| POST | `/me/age` | 登录后补录本人资料或申请、查询及撤回监护申请，字段同上，无需 ticket，已核验生日不可通过个人资料改写 |
| POST | `/me/age/acknowledge` | 记住当前年龄阶段已看过引导 |
| GET | `/me/guardian-consents` | 已核验成年会员查看本人的监护申请，返回脱敏号码、年龄、范围、期限和状态 |
| POST | `/me/guardian-consents/{id}` | action 为 APPROVE、REFUSE 或 WITHDRAW。同意须同时提交 relationshipConfirmed 和 noticeAccepted 为 true，服务端另行检查资格。申请 48 小时有效，APPROVED 后申请人再次校验完成开户才转为 ACTIVE，不授予档案权限 |
| POST | `/auth/wechat/login` | 微信 `code` 换 openid；未绑定返回 `bindTicket` |
| POST | `/auth/wechat/bind-phone` | 微信登录后绑定手机号并登录 |
| POST | `/me/wechat/bind/code` | 给绑定手机号发「绑定微信」验证码（`scene=WECHAT_ACCOUNT_LINK`），未绑定手机号时拒绝 |
| POST | `/me/wechat/bind` | 登录态下绑定当前微信 `{code, deviceId?, smsCode?}`；换绑需短信码 |
| POST | `/me/wechat/unbind/code` | 给绑定手机号发「解绑微信」验证码（`scene=WECHAT_UNBIND`，与绑定码隔离）；未绑定微信返回 409 `WECHAT_NOT_BOUND` |
| POST | `/me/wechat/unbind` | 解绑微信 `{smsCode}`：强制短信验证码 + 已绑定手机号，解绑后微信登录不再关联本账号；未绑定返回 409 `WECHAT_NOT_BOUND` |
| GET | `/me/real-name` | 实名认证状态 |
| POST | `/me/real-name` | 提交实名认证 `{realName, idCardNo}` |
| POST | `/me/password` | 修改密码 `{currentPassword, newPassword}`；账号未设密码时返回 `PASSWORD_NOT_SET` |
| POST | `/me/password/code` | 向当前账号绑定手机号发送「设置密码」验证码（`scene=SET_PASSWORD`）；请求体为空，号码不由客户端指定 |
| POST | `/me/password/set` | 手机号账号首次设密 `{code, newPassword}`；已有密码返回 409 `PASSWORD_ALREADY_SET` |

小程序登录态 JWT 默认有效期 **7 天**（`JWT_EXPIRATION_SECONDS=604800`）。手机号、微信 openid、实名信息均落在 `users` 表（V37 迁移）：手机号与证件号 AES-256-GCM 加密存储，另存 HMAC 查找列用于唯一约束，接口只回传脱敏值。演示环境下每次随机生成六位短信验证码，由后端配置控制是否回传 `demoCode`、不发真实短信；实名核验按约定数据返回四态，由 `app.env=prod` 的启动门禁保证不会带上线。微信相关接口保留给后端能力与历史绑定数据，但演示版小程序 UI 已隐藏微信登录按钮、首次绑定弹窗和「微信绑定」入口，注册/登录/切换账号不依赖 openid。详细流程与测试数据见 `docs/小程序手机号登录与实名认证.md`。

## 站内消息

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/notifications` | 本人消息列表与未读数 |
| POST | `/notifications/{id}/read` | 标记单条已读（幂等） |
| POST | `/notifications/read-all` | 标记本人全部可见个人消息已读，包括最近 200 条之外的消息 |
| POST | `/notifications/read`、`/notifications/unread` | 批量标记已读或未读，请求体 `{"ids":["消息ID"]}` |
| POST | `/notifications/delete` | 批量隐藏本人的个人消息，使用相同请求体。仅更新 `user_notifications.deleted_at`，不处理业务待办或公告 |
| GET | `/plan-invitations/pending` | 当前接收账号未过期、未接收且未关闭的授权直发计划及变更。按 `code` 进入原核对流程 |

消息只由服务端在业务动作发生时写入（家庭邀请的接受/拒绝、安全告警、连续两次漏服家属预警等），没有对客户端开放的发消息接口。**小程序「消息中心」已接通上述三个接口**：进入页面拉取列表与未读数，支持单条已读与全部已读；连续两次漏服的家属预警、安全告警也在这里呈现，不再只在 Web 后台可见。

## 家庭与照护

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/family/invitations` | **已停用**：小程序不再创建邀请码，请改用 `POST /family/care-requests`；接口仅保留给旧客户端 |
| POST | `/family/invitations/claim` | **已停用**：历史 `FAM-` 邀请码的兼容入口；新流程不要求输入任何码 |
| POST | `/family/invitations/{id}/accept` | **已停用**：历史邀请的确认入口（`decision='REJECTED'` 为拒绝） |
| DELETE | `/family/invitations/{id}` | **已停用**：历史邀请的撤销入口（仅 PENDING 可撤销） |
| GET | `/family/care-requests` | 照护申请列表：发给我的（`myRole=TARGET`）与我发起的（`myRole=REQUESTER`） |
| GET | `/family/care-requests/eligibility` | 返回 allowed、code、reason。成年人可按档案分别担任不同角色，年龄未知或未成年不能发起照护他人的申请 |
| POST | `/family/care-requests` | **家属**发起照护申请：`targetPhone` 或 `targetUsername` 二选一 + `relationType`；可选 `offeredProfileId` 附上自己代写的被照护型档案。服务端生成内部处置标识并直接把申请投递到对方消息中心（对方点消息即可审批，无需输入任何码）。未满 14 岁的接收方只能确认已取得监护同意的监护人发起的申请。 |
| GET | `/family/care-requests/by-code/{code}` | **被申请人**按内部标识查看申请（消息链接用）；其他人一律 403 |
| POST | `/family/care-requests/{id}/approve` | **被申请人**审批：无附件时用 `profileId` 选共享档案；有附件时无需传 `profileId`，服务端把附件复制一份到本人账号（本人型，家属关系为空；账号已有本人型档案则 409）。`allowPlanCreation=true` 才授予 `ADD_OTC_REMINDER`（显示为「代录用药计划」，处方药与非处方药均可） |
| POST | `/family/care-requests/{id}/reject` | **被申请人**拒绝，不产生任何关系与授权 |
| DELETE | `/family/care-requests/{id}` | **申请人**撤回尚未处理的申请 |
| GET | `/family/relations` | 照护关系列表。`myRole` 由服务端判定：`CAREGIVER`（我是照护人）展示被照护人的档案（`profilePersonName` / `profileName`），`CARED`（我是被照护人）展示照护人的 `relatedUserName` / `relationType` / `relatedUserPhoneMasked`（掩码手机号，未绑定手机号的账号为空）。照护人视角额外返回 `sentPlans`（最近 5 份授权直发的计划：`medicineNames` / `planCount` / `createdAt` / `status=PENDING｜ACCEPTED｜EXPIRED` / `startReminder`），用于在档案下方回看发送记录；被照护人恒为空数组 |
| PUT | `/family/relations/{id}/authorizations` | 设置细粒度照护权限 |
| PUT | `/family/relations/{id}/plan-permissions/{code}?enabled=` | 被照护人逐项授予或收回照护权限。照护人不能扩大自身权限 |
| PUT | `/family/relations/{id}/self-edit-permissions/{code}?enabled=` | 照护人对档案本人开放逐项自行修改例外，多人时须全体有效关系同意 |
| POST / PUT | `/medication-profiles/{profileId}/medicines`，编辑追加 `/{id}` | 可选 `intendedPopulation` 和 `usageNote`，上限分别为 160 和 240 字符 |
| POST | `/medication-profiles` | 创建用药档案：账号已有启用中的本人型档案时，再建 `SELF` 返回 409 `SELF_PROFILE_EXISTS`（为家人建档应选 `DEPENDENT`） |
| GET | `/medication-profiles` | 查询当前账号可访问档案。照护人把代写的被照护型档案随照护申请交给本人后，本人账号里会生成一份本人型副本（`source_profile_id` 指向原件）；原件仍由照护人维护时，该副本**不在照护人的列表与切换器中重复出现**，但授权访问、代录计划与关系卡仍照常使用它 |
| PUT | `/medication-profiles/{id}` | 修改档案：字段**缺省或 `null` 表示本次不改**，**空串表示清空**（清空病史/过敏史必须传 `""`，传 `null` 会被当成“没提交”）。`profileType` 可传 `SELF` / `DEPENDENT`：改 `DEPENDENT` 必须同时有 `dependentRelation`（否则 400），改 `SELF` 要求账号没有其他启用中的本人型档案且该档案无生效家属关系（否则 409），服务端同步迁移 `owner_user_id` / `primary_contact_user_id` 并把本人型的家属关系置空 |
| DELETE | `/medication-profiles/{id}` | 删除档案（软删除，`status='ARCHIVED'`）：仅所有者/主要联系人可操作；删除后列表、提醒调度、AI 上下文按 `ACTIVE` 过滤即不可见，历史服药记录与审计保留。删除的是当前档案时自动回退到剩余第一份，没有剩余则清空当前选择 |

## 药品与特殊药品目录

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/medicines` | 查询管理员发布的药品 |
| POST | `/admin/medicine-categories` | 维护分类版本 |

特殊管理药品由 `special_medicine_catalog` 标记为药品目录属性，用于用药计划与识别入口的拦截判定；不再有独立的证明申请与复核接口。

## 提醒、服药与告警

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/reminders/otc` | 创建本人/授权监护人的用药提醒（处方药与非处方药均可）。接口保留供服务端/管理脚本使用；小程序已无直接新建提醒入口，用户侧统一走用药计划（`plan-imports`）生成提醒 |
| GET | `/reminders` | 查询当前档案提醒（今日及未来待办，不含 CANCELLED；历史剂次不在此列表） |
| GET | `/reminders/{id}` | 按任务 id 取单条提醒详情，返回与列表同形状的 `ReminderItem`；**不按日期/状态过滤**，到点提醒、漏服预警、已记录漏服、家属连续漏服等站内信 link 中的 taskId 均可通过它直达（包括昨天的 MISSED、CANCELLED、所属计划已软删除的剂次）。权限按任务所属档案校验 `VIEW_REMINDERS`，不存在与无权限统一 404 `REMINDER_NOT_FOUND` |
| GET | `/reminders/calendar` | 按月汇总服药日历；`missedMinutes` 为本机漏服判定时长（5~1440，缺省 60）；计划卡带 `paused` 标记 |
| POST | `/reminders/{id}/actions` | 已服、漏服、跳过、延后、部分服用；`TAKEN`/`PARTIAL` 仅允许本日且时间点不晚于服务器当前时间 + 2 小时，否则 409 `CONFIRM_OUT_OF_WINDOW`；已被自动标记为 `MISSED` 的剂次补记不受此限制 |
| PUT | `/reminders/plans/{planId}` | 修改服药时间点（可同时改剂量），未来排期随之重算 |
| PUT | `/reminders/plans/{planId}/cycle` | 调整周期（持续天数 / 间隔天数），排期随之重算 |
| PUT | `/reminders/plans/{planId}/medicine` | 更正药品 |
| POST | `/reminders/plans/{planId}/pause` | **暂停提醒**（`V29`）：置 `paused_at`，作废未来的待服剂次，返回 `cancelledTasks`；已过时刻未确认的剂次保留，暂停不能当作逃避补记的开关 |
| POST | `/reminders/plans/{planId}/resume` | **恢复提醒**（`V29`）：清暂停标记，按 `schedule_rule` 的时间点重算排期（读不到才退回任务反推），返回 `{added, restored, skippedDuringPause}`；暂停期间错过的剂次记为「跳过」而非漏服 |
| POST | `/reminders/plans/{planId}/enable` | **开启未启用的计划**（`V30`）：按 `schedule_rule` 排期，已过去的时刻记为跳过；重复开启返回 409，疗程已结束返回 409 |
| GET | `/reminders/plan-history` | 计划列表：`profileId` 必填，`status` 取 `PLANS`（未删除全集）/ `ACTIVE`（提醒中）/ `DISABLED`（未启用）/ `PAUSED` / `ENDED` / `STOPPED` / `DELETED` / `ALL`（历史）；返回 `reminderEnabled` 与 `historyStatus`。权限为 `VIEW_REMINDERS`，**不要求档案出现在账号的切换列表里**：照护人可凭授权读取被照护人的档案 |
| GET | `/reminders/plan-history/{id}` | 计划详情：按计划反查所属档案再校验 `VIEW_REMINDERS`，返回用法、时间、起止、来源、确认时间；`canViewRecords` 由 `VIEW_MEDICATION_RECORDS` 决定，为 `true` 时才附带 `records`。无授权的计划统一 404，不区分「不存在」与「无权」 |
| DELETE | `/reminders/plans/{planId}` | **停止计划**（软删除，不可恢复）：作废待服剂次、保留已发生的服药记录 |
| GET | `/medication-records` | 查询不可变服药记录 |
| GET | `/admin/alarms` | 管理员查询告警 |
| POST | `/admin/alarms/{id}/actions` | 处置、关闭、误报或升级告警 |
| GET | `/admin/audit-logs` | 管理员查询审计留痕（操作人、动作、对象、结果） |

**档案 / 计划 / 提醒 / 记录四层关系**：档案（`medication_profiles`）是「谁的容器」，计划（`medication_plans`）是「怎么吃的规则」（药名、用量、时刻、周期、库存），提醒任务（`reminder_tasks`）是规则按日期实例化的「哪天哪刻叫你」，服药记录是不可变的确认事实。提醒永远从计划派生——`uk_plan_schedule(plan_id, scheduled_at)` 唯一键保证同一计划同一时刻只有一条任务。改计划时通过 `reconcile` 重算未来排期，已发生的记录一律不动。

**计划四态（ACTIVE / DISABLED / PAUSED / STOPPED）**：`reminder_enabled=0` 表示「已保存但未启用提醒」，此时不生成任何 `reminder_tasks`，用 `POST /enable` 开启；`paused_at` 非空且未软删除为 `PAUSED`（可逆，`/resume`）；`deleted_at` 非空为 `STOPPED`（不可逆，只留历史）；其余为 `ACTIVE`。过期计划统一显示为 `ENDED`，即使它从未开启过提醒——过期的计划不能再被开启，留在「未启用」里只会误导。暂停与停止都只作废**未来待服**剂次，区别在于能否恢复、以及暂停期间错过的剂次记为「跳过」而非「漏服」。`POST /pause` 对未启用计划返回 409；未暂停计划 `/resume`、已启用计划 `/enable` 同样返回 409。

漏服预警按执行人的设置计算，默认计划时间后 90 分钟。系统自动标记固定比预警晚 30 分钟，补记保留原记录。延后不重置窗口，按同一剂次归并。单次漏服只通知执行人，同计划连续两次漏服才通知已授权且开启接收的照护人。

## 提醒渠道与偏好

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/reminder-channels` | 查询当前用户的渠道设置 |
| GET | `/reminder-channels/preferences` | 当前用户设置，含 `warningMinutes`、`autoMissedMinutes`、`minMinutes`、`maxMinutes` 等，默认预警和自动标记为 90 / 120 分钟 |
| PUT | `/reminder-channels/preferences` | 更新当前用户偏好。`warningMinutes` 范围 5–1410，`autoMissedMinutes` 必须等于 `warningMinutes + 30`，否则返回 400 `INVALID_REMINDER_PREFERENCES` |
| POST | `/reminder-channels/phone-code` | 申请手机号验证码（需配置短信网关） |
| POST | `/reminder-channels/verify-phone` | 提交验证码完成手机号验证 |
| PUT | `/reminder-channels/sms` | 开启 / 关闭短信提醒 |
| GET | `/reminder-channels/deliveries` | 最近投递记录 |
| GET | `/reminder-channels/calendar` | 下载未来 31 天待服任务的 ICS 日历订阅（`profileId` 必填） |

## 用药计划录入助手

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/plan-imports/extract` | multipart：`file` + `profileId` / `familyMode` / `sourceType` / `text` / `consent`，用于药盒、纸质、截图等**带图**资料 |
| POST | `/plan-imports/extract-text` | JSON：同上但无文件，用于语音转写后的文本或长文本粘贴 |
| POST | `/plan-imports/manual` | 表单填写：不识别，直接按手填内容建草稿 |
| GET | `/plan-imports` | **我的待核对草稿**：返回 `DraftSummary[]`（id / sourceType / purpose / profileId / createdAt / summary / candidateCount / imageAvailable），只列本人的 `PENDING` 计划类草稿，按时间倒序最多 20 条 |
| GET | `/plan-imports/{id}` | 取回完整草稿（`originalText` / `candidates` / `model` / `imageAvailable` / `purpose` / `profileId` / `targetProfileId` / `startReminder`），用于「继续编辑」；只允许本人的 `PENDING` 草稿 |
| PUT | `/plan-imports/{id}` | **保存为草稿**：提交核对后的 `plans`，可选 `targetProfileId` / `startReminder`；只写回草稿，不创建计划、不发送给任何人 |
| POST | `/plan-imports/{id}/confirm` | 人工核对后确认：`confirmed` 必须为 true，逐项提交 `plans`；`startReminder` 缺省按 true（立即开启提醒），显式传 false 则只保存计划、不生成提醒任务，可在计划列表用 `/enable` 开启。本人模式直接建计划；家人模式**必须**传 `targetProfileId`，服务端校验发送人在这份档案上持有 `ADD_OTC_REMINDER`，把计划直接推送到档案归属账号的消息中心，不再生成需要复制粘贴的计划码。接收人确认时按 `start_reminder` 决定是否开启提醒 |
| DELETE | `/plan-imports/{id}` | **丢弃草稿**：置 `DISCARDED` 并清空原文与图片，返回 `{id, status, imageCleared}` |
| GET | `/plan-sources/{id}/image` | 读取草稿关联的原始图片（仅本人，不缓存） |

`sourceType` 白名单：`VOICE`、`LONG_TEXT`、`DRUG_PACKAGE`、`PAPER`、`SCREENSHOT`（`MANUAL` 只走 `/manual`）。两种入口的规则差异只在传输层——纯文本没有文件，硬拼 multipart 容易在客户端出错，因此单独给一个 JSON 端点；服务端复用同一套 `extract` 逻辑，鉴权、频次限制（每人每小时 30 次）、审计完全一致。

**草稿生命周期（`V29`）**：`plan_imports.status` 取 `PENDING`（默认）→ `CONFIRMED`（确认生成计划）/ `DISCARDED`（用户主动丢弃或 7 天超时清理）。设计要点：

- **可以不立即应用**：草稿建好后不会自动排提醒，只有 `confirm` 才创建计划；中途离开小程序可随时通过 `GET /plan-imports` 回到「我的草稿」继续编辑或删除。
- **保存与开启提醒是两件事（`V30`）**：`confirm` 可带 `startReminder=false`，计划以 `reminder_enabled=0` 落库且不产生剂次；用户在「我的用药计划」里点「开启用药提醒」后才按 `schedule_rule` 排期。老客户端不传该字段时仍按立即开启处理。
- **丢弃不删行**：审计需要保留「谁在何时放弃了哪份资料」，但原文与原始图片属于个人健康信息，必须一并清空（脱敏留行）；`CREDENTIAL` 认证材料不走清理，避免破坏审核取证链。
- **状态不可逆**：`DISCARDED` 草稿的详情与 `confirm` 都返回 404，不能复活；`CONFIRMED` 草稿的 `confirm` 幂等返回同一批 `planId`，不会重复建计划；对已确认草稿再 `DELETE`/`GET` 返回 409。
- **自动清理**：Quartz `planImportCleanupJob` 每天把超过 7 天仍未确认的 `PENDING` 草稿批量置为 `DISCARDED` 并脱敏，避免含 `MEDIUMBLOB` 原图的孤儿草稿永久留库。

草稿只作为识别结果：`candidates` 里缺失的时刻、间隔会留空并写进 `uncertainties`，必须由用户补齐后才能确认。本人计划只允许落在他自己的 `SELF` 档案；为他人建立必须走家人模式，且发送人需先与对方建立照护关系并取得「代为建立用药计划」授权，计划直接进入对方消息中心，不直接写对方档案。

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

## 登录用户公告

`GET /api/v1/announcements` 需要登录，匿名请求返回 401。响应为 `[{id,title,content,publishedAt}]`，仅包含已到发布时间的 `PUBLISHED` 公告，按发布时间倒序、同一时间按 ID 倒序。无公告返回空数组，不暴露发布人和内部状态。

## 管理后台维护接口

说明书单条响应为 `{id,medicineId,title,versionLabel,content,status,reviewedBy,reviewerName,publishedAt}`，列表返回数组。标题或来源名最多 200 字符，版本最多 64 字符，正文最多 65535 个 UTF-8 字节，三项均必填。无效输入 400，普通用户 403，药品或记录不存在 404，同药版本冲突 409。写入分别记录 `ADMIN_LEAFLET_CREATE`、`ADMIN_LEAFLET_UPDATE`、`ADMIN_LEAFLET_STATUS`，并清理 `medicineCatalog`。药品详情和 AI 以 `published_at DESC, id DESC` 选取每种药最新已发布说明书。

全部位于 `/api/v1/admin/**`，由 `ROLE_ADMIN` 保护，写操作记录审计日志。Web 后台侧边栏与移动端「更多」菜单对应入口：药品资料 `/admin/medicines`、说明书管理 `/admin/leaflets`、分类版本 `/admin/categories`、相互作用 `/admin/interactions`、公告管理 `/admin/announcements`、问答审核 `/admin/ai-review`。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/admin/medicines` | 药品资料列表，支持 `status` / `keyword` 过滤 |
| POST | `/admin/medicines` | 新增药品资料（含规格、批号、适用人群、条码唯一性校验） |
| PUT | `/admin/medicines/{id}` | 编辑药品资料 |
| POST | `/admin/medicines/{id}/status` | 上架 / 下架 |
| GET | `/admin/medicine-categories` | 分类列表及当前启用版本 |
| POST | `/admin/medicine-categories` | 维护分类版本 |
| GET | `/admin/medicine-interactions` | 相互作用条目列表 |
| POST | `/admin/medicine-interactions` | 新增条目（风险等级 + 来源标题/版本） |
| PUT | `/admin/medicine-interactions/{id}` | 编辑条目 |
| POST | `/admin/medicine-interactions/{id}/status` | 启用 / 停用条目 |
| GET | `/admin/medicines/{medicineId}/leaflets` | 指定药品全部状态的说明书 |
| POST | `/admin/medicines/{medicineId}/leaflets` | `{title,versionLabel,content}`，201 创建草稿 |
| PUT | `/admin/leaflets/{id}` | 同上三项，更新原记录。已发布内容立即更新审核人与发布时间 |
| POST | `/admin/leaflets/{id}/status` | `{status}` 仅接受 `DRAFT`、`PUBLISHED`、`RETIRED`。发布由当前管理员审核，转草稿清除审核元数据，下架保留历史审核信息 |
| GET | `/admin/announcements` | 公告列表 |
| POST | `/admin/announcements` | 管理员发布公告，`publishedAt` 可选，填未来本地日期时间（如 `2030-01-10T09:00`），到时才可查询，下架立即不可见 |
| GET | `/admin/announcements/{id}` | 查询管理员可见的公告详情 |
| PUT | `/admin/announcements/{id}` | 修改原公告并重新发布，标题和正文必填，称呼 salutation、署名 signature 与生效时间可选 |
| POST | `/admin/announcements/{id}/offline` | 下架公告 |
| GET | `/admin/ai-conversations` | 问答会话列表，支持 `status` / `userId` 过滤 |
| GET | `/admin/ai-conversations/{id}/messages` | 会话消息明细 |
| POST | `/admin/ai-conversations/{id}/review` | 提交审核结论 |
| DELETE | `/admin/ai-conversations/{id}` | 删除会话及其消息 |

管理员不读取患者个人医疗数据，也不修改服药事实记录；问答审核只处理内容合规，不生成医嘱或剂量建议。

## 用药统计与报告导出

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/statistics` | `profileId` / `from` / `to` / `missedMinutes` 可选；返回按时服药率、漏服/跳过次数、每计划消耗、剩余量、预计可用天数与口径说明 |
| GET | `/statistics/expiring` | `profileId` / `days`（默认 30）可选；返回距有效期不足 N 天且仍有存量的计划 |
| GET | `/statistics/export` | 同 `/statistics` 参数，导出 UTF-8 BOM 的 CSV（`Content-Disposition` 用 `filename*=UTF-8''`） |

完成率 `adherenceRate` 的分子为已完成（含部分），按时率 `onTimeRate` 仅计有效完整服药且实际时间落在原定时间前后 30 分钟内的记录，漏服率 `missedRate` 计已标漏服。三者分母均为已完成加漏服，跳过与待确认不入分母。延后按原始任务去重和归档。缺时间不计按时。`missedMinutes` 为兼容参数，不能把未决任务推算为漏服。

统计与 CSV 均要求 `VIEW_REMINDERS` 及 `VIEW_MEDICATION_RECORDS`，按同一档案、自然月或自选起止日汇总。消耗取有效服药量或可核对的实际分配，缺量或单位不可合计时 `consumptionIncomplete=true`。`firstShortDate` 和 `exhaustedOn` 是按现有未来任务计算的预测。临期接口要求提醒权限，档案药品还要求查看档案或管理档案药品的权限。



手机号重设密码依赖数据库迁移 V47。真实短信网关需将模板标识 RESET_PASSWORD_CODE 配置为重设密码模板，模板参数为 code。

### 用药档案与草稿

创建档案时提交 personName，后端生成“姓名的用药档案”。出生日期允许单数字月份或日，成功后返回 YYYY-MM-DD。身高 heightCm 和体重 weightKg 为可空的两位小数字符串。联系人号码沿用 emergencyContactPhoneMasked 请求键，对新建档案填写实际号码，服务端加密保存。旧记录原有标题、联系人掩码及自由文本会继续读取。

档案草稿保存在独立的加密表。GET /medication-profiles/drafts 返回当前账号的草稿摘要，GET /medication-profiles/drafts/{id} 读取表单，POST /medication-profiles/drafts 新建，PUT /medication-profiles/drafts/{id} 更新。正式创建时可附带 draftId，后端会锁定本人草稿，建档成功后在同一事务中删除草稿记录。生产部署需要先执行 V48。


### 登录后绑定当前微信

GET /me 的 wechatBound 表示当前账号是否已绑定。POST /me/wechat/bind 使用当前登录凭证确定账号，请求包含 wx.login 返回的 code。deviceId 只用于演示。该会话如未在过去五分钟内用账号手机号通过短信验证，接口会返回 WECHAT_PHONE_VERIFICATION_REQUIRED。此时调用 POST /me/wechat/bind/code 发码，再用新的微信 code 和 smsCode 提交。发码接口无需手机号，只发往账号当前绑定号码。成功返回 bound=true，不换发登录令牌。已绑定当前微信时使用新微信 code 重试可再次返回成功。

真实短信网关需配置 WECHAT_ACCOUNT_LINK_CODE 模板，参数为 code。沿用 V37 的 OpenID 唯一索引及短信验证码表，本次无数据库迁移。

### 解除微信绑定

`POST /me/wechat/unbind` 取消当前微信与本账号的关联，解绑后微信登录不会再进入本账号（重新走 bindTicket）。这是高风险操作；演示版已隐藏「微信绑定」入口（接口与数据保留），非演示客户端仍应在「我的 → 账号与安全 → 微信绑定」弹二次确认后调用 `POST /me/wechat/unbind/code` 给绑定手机号发码（`scene=WECHAT_UNBIND`，与绑定码互不通用），再用 `{smsCode}` 提交解绑。服务端先验手机号验证码，再加行锁复核登录态与账号状态，最后清空 openid / unionid 并记审计 `WECHAT_UNBIND`。未绑定手机号、未绑定微信、重复解绑分别返回 `PHONE_REQUIRED_BEFORE_UNBIND`、`WECHAT_NOT_BOUND`（均 409）；验证码错误/过期沿用 `SMS_CODE_*` 错误码。界面为绑定（蓝）与解绑（红）分别给出成功、失败、未绑定、重复解绑提示。沿用 V37 表结构，无数据库迁移；真实短信网关需配置 `WECHAT_UNBIND_CODE` 模板。

### 药量、有效期与未记录服用预警

V49 增加预警偏好、库存状态和服药记录扣减字段。录入助手确认接口须提供每盒／袋规格 packageSize、盒／袋数 packageCount、计量单位 quantityUnit 和有效期 expiryDate。后端计算库存合计。保存草稿允许缺少库存资料。历史记录中未知字段保持为空，旧的未接收邀请如缺库存信息，需由发送方补录并重新发送。

PUT /reminder-channels/preferences 增加 doseWarningEnabled、warningMinutes、careAlertsEnabled、expiryWarningDays 与 lowStockThreshold。Quartz 在启用时后台推送站内消息，不将未记录自动标为漏服。POST /reminders/{id}/actions 支持 actualQuantity 与 actualUnit，PUT /reminders/{id}/intake 用于本人更正或撤销，POST /reminders/plans/{id}/stock 用于补录或补货。计划库存目前各计划仅有一条有效期记录，同计划只允许补同单位、同有效期存量。档案药品支持分条登记批次，过期检查逐条判断。

POST /ai/reply-speech 接收本次要朗读的文字，由项目服务器上的本地 eSpeak NG 生成 WAV，不发送至第三方语音接口。部署时在服务器安装含普通话音色的 eSpeak NG，设置 AI_LOCAL_TTS_EXECUTABLE 为可信的可执行文件路径。未配置时 API 返回 503，小程序提示语音不可用。AI 自动播报默认关闭，设置保存在设备本地。

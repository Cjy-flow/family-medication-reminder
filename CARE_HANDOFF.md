# 家庭照护交接变更清单

## 复现与历史核对

改动前运行的 chatSourcesHaveDistinctProfileIdsAndSeparatePlansAfterProfileOnlyApproval 使用隔离库动态生成两个账号和档案 ID。申请只带 offeredProfileId，未带 planTokens。接收后状态为 APPROVED，关系指向新的 SELF 档案。源计划仍关联原 DEPENDENT 档案。按两份 ID 调用 plan-history 的 ACTIVE 筛选，分别得到 1 条和 0 条。此记录没有被创建者过滤。旧界面未提供携带接收 ID 的结果按钮，提醒页默认使用本人档案。消息审批方法还被未闭合的块注释跳过。

使用只读核对脚本时，第一组结果按申请 ID 分组。attached_count 只表示当次附带的数量，行内列出的计划是两份档案的候选关联，不能据此判定每一项已发送。第二组按邀请 ID 和实际计划来源查后续新录入计划。先核实 target_user_id、received_owner、关系和授权，再检查实际计划档案、提醒启用状态、首次待服时间及页面 profileId。旧申请只保存计划内容指纹，计划修改后可能无法仅凭指纹还原原始选项。

历史上已复制且双方 ID 不同的档案保留原状。先按申请列出涉及的计划、库存、服药事实、发送和授权记录，核对两边各自新增内容，逐条确认保留的主档案及关联迁移方案。经确认并备份后才考虑处理。未执行生产数据修复。

## 上线注意

后端需先完成 V52 迁移并和小程序一同升级。旧版已发的计划包按原先的开启提醒安排展示，接收端需明确确认。新发送默认暂不开启提醒，后续代录授权独立勾选。首次接收时未选的在用计划会停止待办排期，保留原记录待补发。暂停或需专项审核的在用计划先提示核对，避免静默停用。

## 档案、入口和消息处理

- [miniprogram/pages/family/family.js](miniprogram/pages/family/family.js)
- [miniprogram/pages/family/family.wxml](miniprogram/pages/family/family.wxml)
- [miniprogram/pages/profile-detail/profile-detail.js](miniprogram/pages/profile-detail/profile-detail.js)
- [miniprogram/pages/profile-detail/profile-detail.wxml](miniprogram/pages/profile-detail/profile-detail.wxml)
- [miniprogram/pages/profiles/profiles.js](miniprogram/pages/profiles/profiles.js)
- [miniprogram/pages/profiles/profiles.wxml](miniprogram/pages/profiles/profiles.wxml)
- [miniprogram/pages/profile-create/profile-create.js](miniprogram/pages/profile-create/profile-create.js)
- [miniprogram/pages/profile-create/profile-create.wxml](miniprogram/pages/profile-create/profile-create.wxml)
- [miniprogram/pages/home/home.js](miniprogram/pages/home/home.js)
- [miniprogram/pages/home/home.wxml](miniprogram/pages/home/home.wxml)
- [miniprogram/pages/profile/profile.js](miniprogram/pages/profile/profile.js)
- [miniprogram/pages/profile/profile.wxml](miniprogram/pages/profile/profile.wxml)
- [miniprogram/pages/plan-code/plan-code.js](miniprogram/pages/plan-code/plan-code.js)
- [miniprogram/pages/plan-code/plan-code.wxml](miniprogram/pages/plan-code/plan-code.wxml)
- [miniprogram/pages/plan-list/plan-list.js](miniprogram/pages/plan-list/plan-list.js)
- [miniprogram/pages/plan-list/plan-list.wxml](miniprogram/pages/plan-list/plan-list.wxml)
- [miniprogram/pages/reminders/reminders.js](miniprogram/pages/reminders/reminders.js)
- [miniprogram/pages/reminders/reminders.wxml](miniprogram/pages/reminders/reminders.wxml)
- [miniprogram/pages/ai/ai.js](miniprogram/pages/ai/ai.js)
- [miniprogram/pages/plan-history/plan-history.js](miniprogram/pages/plan-history/plan-history.js)
- [miniprogram/components/plan-assistant/plan-assistant.js](miniprogram/components/plan-assistant/plan-assistant.js)
- [miniprogram/utils/api.js](miniprogram/utils/api.js)
- [miniprogram/utils/format.js](miniprogram/utils/format.js)
- [miniprogram/utils/care-receipt.js](miniprogram/utils/care-receipt.js)

## 后端

- [backend/src/main/java/com/example/medremind/controller/PlanImportController.java](backend/src/main/java/com/example/medremind/controller/PlanImportController.java)
- [backend/src/main/java/com/example/medremind/dto/FamilyDtos.java](backend/src/main/java/com/example/medremind/dto/FamilyDtos.java)
- [backend/src/main/java/com/example/medremind/service/FamilyService.java](backend/src/main/java/com/example/medremind/service/FamilyService.java)
- [backend/src/main/java/com/example/medremind/service/MedicationProfileService.java](backend/src/main/java/com/example/medremind/service/MedicationProfileService.java)
- [backend/src/main/java/com/example/medremind/service/CarePlanHandoff.java](backend/src/main/java/com/example/medremind/service/CarePlanHandoff.java)
- [backend/src/main/java/com/example/medremind/service/PlanImportService.java](backend/src/main/java/com/example/medremind/service/PlanImportService.java)
- [backend/src/main/java/com/example/medremind/service/PlanInventoryService.java](backend/src/main/java/com/example/medremind/service/PlanInventoryService.java)
- [backend/src/main/java/com/example/medremind/service/ReminderService.java](backend/src/main/java/com/example/medremind/service/ReminderService.java)
- [backend/src/main/java/com/example/medremind/service/ReminderAlertService.java](backend/src/main/java/com/example/medremind/service/ReminderAlertService.java)
- [backend/src/main/java/com/example/medremind/service/ReminderPreferenceService.java](backend/src/main/java/com/example/medremind/service/ReminderPreferenceService.java)
- [backend/src/main/java/com/example/medremind/service/ReminderDeliveryScheduler.java](backend/src/main/java/com/example/medremind/service/ReminderDeliveryScheduler.java)
- [backend/src/main/java/com/example/medremind/repository/FamilyRepository.java](backend/src/main/java/com/example/medremind/repository/FamilyRepository.java)
- [backend/src/main/java/com/example/medremind/repository/MedicationProfileRepository.java](backend/src/main/java/com/example/medremind/repository/MedicationProfileRepository.java)
- [backend/src/main/java/com/example/medremind/repository/ReminderRepository.java](backend/src/main/java/com/example/medremind/repository/ReminderRepository.java)
- [backend/src/main/java/com/example/medremind/repository/PlanHistoryRepository.java](backend/src/main/java/com/example/medremind/repository/PlanHistoryRepository.java)
- [backend/src/main/java/com/example/medremind/ai/AiAuthorizedContextRepository.java](backend/src/main/java/com/example/medremind/ai/AiAuthorizedContextRepository.java)

## 迁移和只读排查

- [database/migrations/V52__care_shared_profile.sql](database/migrations/V52__care_shared_profile.sql)
- [database/care_handoff_review.sql](database/care_handoff_review.sql)

## 验证

- [backend/src/test/java/com/example/medremind/CareRequestPlanShareTests.java](backend/src/test/java/com/example/medremind/CareRequestPlanShareTests.java)
- [backend/src/test/resources/isolation-schema.sql](backend/src/test/resources/isolation-schema.sql)
- [scripts/test-care-handoff.cjs](scripts/test-care-handoff.cjs)
- [scripts/test-care-reminders.cjs](scripts/test-care-reminders.cjs)
- [scripts/test-ai-profiles.cjs](scripts/test-ai-profiles.cjs)


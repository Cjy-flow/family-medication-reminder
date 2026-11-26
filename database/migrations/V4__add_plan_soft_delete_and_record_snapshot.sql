-- ============================================================================
-- 用药提醒模块落地所需的两处结构性补充。
--
-- 这两列都不是"顺手加的"，而是前端既有行为在库里找不到落点：
-- 没有它们，要么功能表达不出来，要么会把已经写入的历史改写成另一回事。
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 1) 计划的软删除时刻
--
-- 删除用药计划在界面上是"计划已删除"这个标记，且残留的提醒仍要能看到并标注出来。
-- medication_plans.status 的取值是 ACTIVE/STOPPED/EXPIRED，表达的是"疗程状态"，
-- 既没有时刻、也不等价于"用户删除了这条计划"——疗程结束和用户主动删除是两件事。
--
-- 同时把 status 置为 STOPPED，保留原 CHECK 约束的语义（没有新增取值）。
-- 不做物理删除：删计划时该计划下的历史服药记录必须继续可读。
-- ---------------------------------------------------------------------------
ALTER TABLE medication_plans ADD COLUMN deleted_at DATETIME NULL AFTER status;

-- ---------------------------------------------------------------------------
-- 2) 服药记录的药名快照
--
-- medication_records 原本只能经 reminder_task -> plan -> medicine 反查出药名，
-- 于是"换药"一旦发生，用户过去所有已确认的服药记录都会被显示成新药名——
-- 那等于篡改既成事实：他当时吃的确实是旧药。
--
-- 记录表按设计是追加式事实（只 INSERT，不 UPDATE/DELETE），所以药名必须在写入那一刻定格。
-- ---------------------------------------------------------------------------
ALTER TABLE medication_records ADD COLUMN medicine_name VARCHAR(100) NULL AFTER action;

-- 回填既有行：能取到的当前药名至少比 NULL 更接近事实。
-- 这些行发生在本次迁移之前，无从得知换药历史，所以只作为兜底而不是"正确值"。
UPDATE medication_records r
  JOIN reminder_tasks t ON t.id = r.reminder_task_id
  JOIN medication_plans p ON p.id = t.plan_id
  JOIN medicines m ON m.id = p.medicine_id
   SET r.medicine_name = m.display_name
 WHERE r.medicine_name IS NULL;

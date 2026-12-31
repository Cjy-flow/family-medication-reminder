-- 开题报告「用药档案 / 用药提醒 / 智能问答 / 统计」缺口的底层结构
--
-- 这一版只加"现在没有、但研究内容明确要求"的字段与表，不改动既有语义：
--   1. 档案补病史、过敏史（智能问答与相互作用提示都要用）；
--   2. 药品目录补条码（扫码辅助录入的查询键）；
--   3. 用药计划补剂量数值、库存数量与有效期（消耗统计、剩余估算、30 天预警）；
--   4. 新增药物相互作用知识表（可核对来源）；
--   5. 新增提醒告警去重表（漏服补提醒、到期预警都要保证"同一件事只提醒一次"）。

ALTER TABLE medication_profiles
  ADD COLUMN medical_history TEXT NULL AFTER birth_date,
  ADD COLUMN allergy_history TEXT NULL AFTER medical_history;

ALTER TABLE medicines
  ADD COLUMN barcode VARCHAR(64) NULL AFTER display_name,
  ADD UNIQUE KEY uk_medicines_barcode (barcode);

ALTER TABLE medication_plans
  -- 剂量数值用于"消耗量"计算；dosage_text 仍保留给人看，两者不互相替代
  ADD COLUMN dose_amount DECIMAL(10,2) NULL AFTER dosage_text,
  ADD COLUMN dose_unit VARCHAR(16) NULL AFTER dose_amount,
  -- 库存按计划记：一盒药对应一个正在服用的计划，避免再引入一套库存台账
  ADD COLUMN total_quantity DECIMAL(10,2) NULL AFTER frequency_text,
  ADD COLUMN remaining_quantity DECIMAL(10,2) NULL AFTER total_quantity,
  ADD COLUMN quantity_unit VARCHAR(16) NULL AFTER remaining_quantity,
  ADD COLUMN expiry_date DATE NULL AFTER end_date;

CREATE TABLE medicine_interactions (
  id CHAR(36) PRIMARY KEY,
  medicine_id CHAR(36) NOT NULL,
  -- 相互作用对象按通用名记录，不要求对方也在目录里：
  -- 用户可能同时服用院外购买的药，目录不可能穷举
  interacting_generic VARCHAR(160) NOT NULL,
  risk_level VARCHAR(16) NOT NULL,
  summary VARCHAR(500) NOT NULL,
  advice VARCHAR(500) NOT NULL,
  source_title VARCHAR(200) NOT NULL,
  source_version VARCHAR(64) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_interaction_medicine FOREIGN KEY (medicine_id) REFERENCES medicines(id),
  CONSTRAINT chk_interaction_risk CHECK (risk_level IN ('HIGH', 'MEDIUM', 'LOW')),
  CONSTRAINT chk_interaction_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
  UNIQUE KEY uk_interaction_pair (medicine_id, interacting_generic)
) ENGINE=InnoDB COMMENT='教学用相互作用摘录，不替代说明书与医生判断';

CREATE TABLE reminder_alerts (
  id CHAR(36) PRIMARY KEY,
  user_id CHAR(36) NOT NULL,
  alert_type VARCHAR(32) NOT NULL,
  -- 去重键由业务拼接（任务 id / 计划 id + 日期），保证同一件事只提醒一次
  dedupe_key VARCHAR(160) NOT NULL,
  title VARCHAR(120) NOT NULL,
  body VARCHAR(400) NOT NULL,
  channel VARCHAR(24) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_alert_user FOREIGN KEY (user_id) REFERENCES users(id),
  UNIQUE KEY uk_alert_dedupe (user_id, alert_type, dedupe_key)
) ENGINE=InnoDB;

-- 过敏原映射：过敏史是自由文本，单靠药名匹配不到"青霉素类"这类类别词，
-- 用一张小映射表把药品与常见过敏原说法连起来，仍属可核对的本地知识。
CREATE TABLE medicine_allergens (
  id CHAR(36) PRIMARY KEY,
  medicine_id CHAR(36) NOT NULL,
  allergen_term VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_allergen_medicine FOREIGN KEY (medicine_id) REFERENCES medicines(id),
  UNIQUE KEY uk_allergen_term (medicine_id, allergen_term)
) ENGINE=InnoDB;

-- 手机号改为密文存储：AES-256-GCM 的 Base64（含版本前缀 v1:）约 60~80 字符，
-- 历史明文仍可读，下一次写入时自动转成密文。
ALTER TABLE user_reminder_channels MODIFY COLUMN phone VARCHAR(255) NULL;

-- ---------- 演示数据：条码 ----------
UPDATE medicines SET barcode = '6901234567892' WHERE id = 'med-demo-1';
UPDATE medicines SET barcode = '6901234567908' WHERE id = 'med-demo-2';
UPDATE medicines SET barcode = '6901234567915' WHERE id = 'med-demo-3';

-- ---------- 演示数据：相互作用 ----------
-- 来源统一标注为教学摘录，避免被误当成临床决策依据。
INSERT INTO medicine_interactions
  (id, medicine_id, interacting_generic, risk_level, summary, advice, source_title, source_version, status)
SELECT 'int-demo-1', 'med-demo-2', '阿司匹林', 'HIGH',
   '布洛芬与阿司匹林同属非甾体抗炎药，合用会增加胃肠道出血风险，并可能削弱低剂量阿司匹林的抗血小板作用。',
   '不要自行合用；如医生已同时开具，按医嘱服用并留意黑便、腹痛等出血迹象。',
   '教学用相互作用摘录（NSAIDs 类）', 'v1.0', 'ACTIVE' FROM medicines WHERE id='med-demo-2'
UNION ALL
SELECT 'int-demo-2', 'med-demo-2', '华法林', 'HIGH',
   '布洛芬可能增加华法林的出血风险，同时可能引起胃黏膜损伤。',
   '合用需由医生评估并监测凝血指标，不要自行加服止痛药。',
   '教学用相互作用摘录（抗凝药）', 'v1.0', 'ACTIVE' FROM medicines WHERE id='med-demo-2'
UNION ALL
SELECT 'int-demo-3', 'med-demo-1', '华法林', 'MEDIUM',
   '对乙酰氨基酚长期或大剂量使用时，可能增强华法林的抗凝作用。',
   '偶尔按说明书剂量使用通常风险较低；连续使用或加大剂量前请咨询医生。',
   '教学用相互作用摘录（抗凝药）', 'v1.0', 'ACTIVE' FROM medicines WHERE id='med-demo-1'
UNION ALL
SELECT 'int-demo-4', 'med-demo-3', '华法林', 'MEDIUM',
   '阿莫西林可能改变肠道菌群，进而增强华法林的抗凝作用。',
   '合用期间按医嘱监测凝血指标，出现异常出血及时就医。',
   '教学用相互作用摘录（抗菌药）', 'v1.0', 'ACTIVE' FROM medicines WHERE id='med-demo-3'
UNION ALL
SELECT 'int-demo-5', 'med-demo-3', '甲氨蝶呤', 'HIGH',
   '青霉素类可能减少甲氨蝶呤排泄，使其血药浓度升高、毒性增加。',
   '两药合用必须由医生评估，不要自行同时使用。',
   '教学用相互作用摘录（抗菌药）', 'v1.0', 'ACTIVE' FROM medicines WHERE id='med-demo-3'
UNION ALL
SELECT 'int-demo-6', 'med-demo-1', '布洛芬', 'MEDIUM',
   '对乙酰氨基酚与布洛芬都有解热镇痛作用，叠加使用不增加疗效，却会增加肝肾负担。',
   '需要交替使用时，应记录每次用药时间与剂量，避免同类药物过量。',
   '教学用相互作用摘录（解热镇痛药）', 'v1.0', 'ACTIVE' FROM medicines WHERE id='med-demo-1';

-- ---------- 演示数据：过敏原映射 ----------
INSERT INTO medicine_allergens (id, medicine_id, allergen_term) SELECT 'alg-demo-1', 'med-demo-3', '青霉素' FROM medicines WHERE id='med-demo-3'
UNION ALL
SELECT 'alg-demo-2', 'med-demo-3', '青霉素类' FROM medicines WHERE id='med-demo-3'
UNION ALL
SELECT 'alg-demo-3', 'med-demo-3', '阿莫西林' FROM medicines WHERE id='med-demo-3'
UNION ALL
SELECT 'alg-demo-4', 'med-demo-2', '布洛芬' FROM medicines WHERE id='med-demo-2'
UNION ALL
SELECT 'alg-demo-5', 'med-demo-2', '非甾体抗炎药' FROM medicines WHERE id='med-demo-2'
UNION ALL
SELECT 'alg-demo-6', 'med-demo-2', 'NSAIDs' FROM medicines WHERE id='med-demo-2'
UNION ALL
SELECT 'alg-demo-7', 'med-demo-1', '对乙酰氨基酚' FROM medicines WHERE id='med-demo-1'
UNION ALL
SELECT 'alg-demo-8', 'med-demo-1', '扑热息痛' FROM medicines WHERE id='med-demo-1';

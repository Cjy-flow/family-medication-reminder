-- V63：药品目录补齐识别字段 + 说明书内容结构化
--
-- 1) 药品目录：同名药品可能对应不同商品名、剂型、厂家或批准文号，
--    这四列都允许 NULL，按“确有必要才填”处理，不回填假数据；
--    同名不同规格/剂型/厂家/批准文号的区分始终以药品 id 为准，不以名称判定重复。
ALTER TABLE medicines
  ADD COLUMN trade_name VARCHAR(160) NULL COMMENT '商品名' AFTER display_name,
  ADD COLUMN dosage_form VARCHAR(64) NULL COMMENT '剂型' AFTER trade_name,
  ADD COLUMN manufacturer VARCHAR(160) NULL COMMENT '生产厂家' AFTER dosage_form,
  ADD COLUMN approval_number VARCHAR(64) NULL COMMENT '批准文号（国药准字等）' AFTER manufacturer;

-- 2) 说明书内容结构化：与既有 content（全文）并存，逐项可空。
--    信息缺失时前端标记“待补充”，不允许编造；AI 检索优先取结构化项，缺项回退全文。
ALTER TABLE medicine_leaflets
  ADD COLUMN ingredients TEXT NULL COMMENT '成分' AFTER content,
  ADD COLUMN indications TEXT NULL COMMENT '适应症或功能主治' AFTER ingredients,
  ADD COLUMN dosage TEXT NULL COMMENT '用法用量' AFTER indications,
  ADD COLUMN contraindications TEXT NULL COMMENT '禁忌' AFTER dosage,
  ADD COLUMN adverse_reactions TEXT NULL COMMENT '不良反应' AFTER contraindications,
  ADD COLUMN precautions TEXT NULL COMMENT '注意事项' AFTER adverse_reactions,
  ADD COLUMN special_populations TEXT NULL COMMENT '特殊人群相关说明' AFTER precautions,
  ADD COLUMN interactions TEXT NULL COMMENT '药物相互作用' AFTER special_populations;

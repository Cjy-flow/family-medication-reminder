-- 只登记用户核实的包装或说明书资料，不回填旧记录。
ALTER TABLE profile_medicines ADD COLUMN intended_population VARCHAR(160) NULL;
ALTER TABLE profile_medicines ADD COLUMN usage_note VARCHAR(240) NULL;

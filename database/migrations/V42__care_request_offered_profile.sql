-- 照护申请可附带一份「代写的用药档案」。
--
-- 场景：李二 帮李大爷把档案和药品先录好（在自己账号下建一份被照护型档案），
-- 申请照护时一并送出；李大爷 同意后，这份档案复制一份到他账号（本人型），
-- 原件仍留在李二 账号。两边各留一份，谁都不必交出自己的数据。
--
-- profile_id 仍表示「审批通过后共享/接收的那份档案」：附带档案时指向新复制出来的本人档案；
-- offered_profile_id 记录申请人当时附上的是哪一份，用于审批时复制与页面展示。
ALTER TABLE care_requests
  ADD COLUMN offered_profile_id CHAR(36) NULL COMMENT '申请人附带的代写档案；审批后复制到档案主人账号' AFTER profile_id,
  ADD CONSTRAINT fk_care_request_offered_profile
      FOREIGN KEY (offered_profile_id) REFERENCES medication_profiles(id);

ALTER TABLE care_requests
  MODIFY COLUMN profile_id CHAR(36) NULL COMMENT '审批通过后共享/接收的档案；拒绝或待处理时为空';

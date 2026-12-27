-- Old requests remain profile-only. The bundle contains only fingerprints, no medication text.
ALTER TABLE care_requests
    ADD COLUMN plan_bundle TEXT NULL,
    ADD COLUMN plans_only TINYINT NOT NULL DEFAULT 0;

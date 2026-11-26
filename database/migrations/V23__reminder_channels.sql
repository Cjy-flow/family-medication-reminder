CREATE TABLE user_reminder_channels (
 user_id CHAR(36) PRIMARY KEY,
 phone VARCHAR(24) NULL,
 phone_verified BOOLEAN NOT NULL DEFAULT FALSE,
 sms_enabled BOOLEAN NOT NULL DEFAULT FALSE,
 verification_hash CHAR(64) NULL,
 verification_until DATETIME NULL,
 verification_sent_at DATETIME NULL,
 verification_attempts INTEGER NOT NULL DEFAULT 0,
 FOREIGN KEY(user_id) REFERENCES users(id)
) ENGINE=InnoDB;
CREATE TABLE reminder_deliveries (
 id CHAR(36) PRIMARY KEY,
 user_id CHAR(36) NOT NULL,
 task_id CHAR(36) NOT NULL,
 channel VARCHAR(24) NOT NULL,
 status VARCHAR(24) NOT NULL,
 attempts INTEGER NOT NULL DEFAULT 0,
 note VARCHAR(200) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_reminder_delivery(user_id,task_id,channel),
 FOREIGN KEY(user_id) REFERENCES users(id),
 FOREIGN KEY(task_id) REFERENCES reminder_tasks(id)
) ENGINE=InnoDB;
CREATE TABLE phone_verification_events (
 id CHAR(36) PRIMARY KEY,
 user_id CHAR(36) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;

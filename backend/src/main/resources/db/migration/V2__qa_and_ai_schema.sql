-- Minimum baseline: accounts, question answering, and AI prompt execution.

CREATE TABLE `sys_account` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `username` VARCHAR(64) NOT NULL,
    `password_hash` VARCHAR(255) NOT NULL,
    `display_name` VARCHAR(64) NOT NULL,
    `email` VARCHAR(128) DEFAULT NULL,
    `status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    `failed_login_count` SMALLINT UNSIGNED NOT NULL DEFAULT 0,
    `locked_until` DATETIME(3) DEFAULT NULL,
    `last_login_at` DATETIME(3) DEFAULT NULL,
    `password_changed_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`),
    UNIQUE KEY `uk_email` (`email`),
    KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `qa_topic` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `topic_code` VARCHAR(64) NOT NULL,
    `topic_name` VARCHAR(64) NOT NULL,
    `answer_strategy` VARCHAR(32) NOT NULL DEFAULT 'STANDARD',
    `sort_order` INT NOT NULL DEFAULT 0,
    `enabled` BOOLEAN NOT NULL DEFAULT TRUE,
    `description` VARCHAR(255) DEFAULT NULL,
    `lock_version` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_topic_code` (`topic_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `qa_session` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `public_id` CHAR(26) NOT NULL,
    `account_id` BIGINT UNSIGNED DEFAULT NULL,
    `title` VARCHAR(120) DEFAULT NULL,
    `source_channel` VARCHAR(32) NOT NULL DEFAULT 'WEB',
    `status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    `last_active_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `expires_at` DATETIME(3) NOT NULL,
    `closed_at` DATETIME(3) DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_public_id` (`public_id`),
    KEY `idx_account_active` (`account_id`, `last_active_at`),
    KEY `idx_status_expires` (`status`, `expires_at`),
    CONSTRAINT `fk_session_account` FOREIGN KEY (`account_id`) REFERENCES `sys_account` (`id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `qa_message` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `session_id` BIGINT UNSIGNED NOT NULL,
    `seq_no` INT UNSIGNED NOT NULL,
    `client_request_id` VARCHAR(64) DEFAULT NULL,
    `role` VARCHAR(16) NOT NULL,
    `content_redacted` MEDIUMTEXT NOT NULL,
    `detected_topic_id` BIGINT UNSIGNED DEFAULT NULL,
    `pii_detected` BOOLEAN NOT NULL DEFAULT FALSE,
    `redaction_info` JSON DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_session_seq` (`session_id`, `seq_no`),
    UNIQUE KEY `uk_session_client_request` (`session_id`, `client_request_id`),
    KEY `idx_session_created` (`session_id`, `created_at`),
    CONSTRAINT `fk_msg_session` FOREIGN KEY (`session_id`) REFERENCES `qa_session` (`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_msg_topic` FOREIGN KEY (`detected_topic_id`) REFERENCES `qa_topic` (`id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `qa_answer` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `message_id` BIGINT UNSIGNED NOT NULL,
    `question_message_id` BIGINT UNSIGNED NOT NULL,
    `topic_id` BIGINT UNSIGNED DEFAULT NULL,
    `answer_status` VARCHAR(24) NOT NULL DEFAULT 'GENERATING',
    `conclusion_summary` TEXT DEFAULT NULL,
    `action_steps` JSON DEFAULT NULL,
    `evidence_checklist` JSON DEFAULT NULL,
    `cautions` JSON DEFAULT NULL,
    `refusal_code` VARCHAR(32) DEFAULT NULL,
    `disclaimer_text` VARCHAR(500) NOT NULL DEFAULT '本回答仅供参考，不构成正式法律意见。涉及重大争议请咨询专业律师。',
    `citation_coverage` DECIMAL(5,2) DEFAULT NULL,
    `completed_at` DATETIME(3) DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_answer_message` (`message_id`),
    UNIQUE KEY `uk_answer_question` (`question_message_id`),
    KEY `idx_answer_topic` (`topic_id`),
    KEY `idx_answer_status` (`answer_status`),
    CONSTRAINT `fk_answer_message` FOREIGN KEY (`message_id`) REFERENCES `qa_message` (`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_answer_question` FOREIGN KEY (`question_message_id`) REFERENCES `qa_message` (`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_answer_topic` FOREIGN KEY (`topic_id`) REFERENCES `qa_topic` (`id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `qa_answer_claim` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `answer_id` BIGINT UNSIGNED NOT NULL,
    `claim_no` SMALLINT UNSIGNED NOT NULL,
    `claim_type` VARCHAR(24) NOT NULL,
    `claim_text` TEXT NOT NULL,
    `support_status` VARCHAR(16) NOT NULL DEFAULT 'SUPPORTED',
    `sort_order` SMALLINT UNSIGNED NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_answer_claim` (`answer_id`, `claim_no`),
    KEY `idx_answer_sort` (`answer_id`, `sort_order`),
    CONSTRAINT `fk_claim_answer` FOREIGN KEY (`answer_id`) REFERENCES `qa_answer` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `qa_answer_citation` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `claim_id` BIGINT UNSIGNED NOT NULL,
    `document_version_id` BIGINT UNSIGNED NOT NULL,
    `chunk_ref_id` BIGINT UNSIGNED NOT NULL,
    `citation_no` SMALLINT UNSIGNED NOT NULL,
    `retrieval_rank` SMALLINT UNSIGNED DEFAULT NULL,
    `relevance_score` DECIMAL(7,6) DEFAULT NULL,
    `source_title_snapshot` VARCHAR(255) NOT NULL,
    `source_label_snapshot` VARCHAR(64) NOT NULL,
    `section_snapshot` VARCHAR(255) DEFAULT NULL,
    `article_no_snapshot` VARCHAR(64) DEFAULT NULL,
    `source_url_snapshot` VARCHAR(1024) DEFAULT NULL,
    `quote_snapshot` TEXT NOT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_claim_chunk` (`claim_id`, `chunk_ref_id`),
    KEY `idx_citation_doc_version` (`document_version_id`),
    KEY `idx_citation_chunk_ref` (`chunk_ref_id`),
    CONSTRAINT `fk_citation_claim` FOREIGN KEY (`claim_id`) REFERENCES `qa_answer_claim` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `ai_prompt` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `prompt_code` VARCHAR(64) NOT NULL,
    `prompt_name` VARCHAR(128) NOT NULL,
    `purpose` VARCHAR(255) NOT NULL,
    `status` VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    `current_version_id` BIGINT UNSIGNED DEFAULT NULL,
    `created_by` BIGINT UNSIGNED DEFAULT NULL,
    `lock_version` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_prompt_code` (`prompt_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `ai_prompt_version` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `prompt_id` BIGINT UNSIGNED NOT NULL,
    `version_no` VARCHAR(32) NOT NULL,
    `template_text` MEDIUMTEXT NOT NULL,
    `variables_schema` JSON NOT NULL,
    `model_parameters` JSON DEFAULT NULL,
    `content_sha256` CHAR(64) NOT NULL,
    `status` VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    `created_by` BIGINT UNSIGNED DEFAULT NULL,
    `approved_by` BIGINT UNSIGNED DEFAULT NULL,
    `approved_at` DATETIME(3) DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_prompt_version` (`prompt_id`, `version_no`),
    UNIQUE KEY `uk_prompt_content` (`prompt_id`, `content_sha256`),
    UNIQUE KEY `uk_pv_id_prompt` (`id`, `prompt_id`),
    CONSTRAINT `fk_pv_prompt` FOREIGN KEY (`prompt_id`) REFERENCES `ai_prompt` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `ai_generation_run` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `run_key` CHAR(26) NOT NULL,
    `session_id` BIGINT UNSIGNED DEFAULT NULL,
    `question_message_id` BIGINT UNSIGNED DEFAULT NULL,
    `answer_id` BIGINT UNSIGNED DEFAULT NULL,
    `prompt_version_id` BIGINT UNSIGNED NOT NULL,
    `model_provider` VARCHAR(32) NOT NULL,
    `model_name` VARCHAR(128) NOT NULL,
    `status` VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    `retrieval_trace` JSON DEFAULT NULL,
    `retrieved_chunk_count` INT NOT NULL DEFAULT 0,
    `input_tokens` INT NOT NULL DEFAULT 0,
    `output_tokens` INT NOT NULL DEFAULT 0,
    `latency_ms` INT NOT NULL DEFAULT 0,
    `started_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `finished_at` DATETIME(3) DEFAULT NULL,
    `error_code` VARCHAR(64) DEFAULT NULL,
    `error_message` VARCHAR(1000) DEFAULT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_run_key` (`run_key`),
    KEY `idx_run_session` (`session_id`),
    KEY `idx_run_question` (`question_message_id`),
    KEY `idx_run_answer` (`answer_id`),
    KEY `idx_run_prompt` (`prompt_version_id`),
    KEY `idx_run_status` (`status`),
    CONSTRAINT `fk_run_session` FOREIGN KEY (`session_id`) REFERENCES `qa_session` (`id`) ON DELETE SET NULL,
    CONSTRAINT `fk_run_question` FOREIGN KEY (`question_message_id`) REFERENCES `qa_message` (`id`) ON DELETE SET NULL,
    CONSTRAINT `fk_run_answer` FOREIGN KEY (`answer_id`) REFERENCES `qa_answer` (`id`) ON DELETE SET NULL,
    CONSTRAINT `fk_run_prompt` FOREIGN KEY (`prompt_version_id`) REFERENCES `ai_prompt_version` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

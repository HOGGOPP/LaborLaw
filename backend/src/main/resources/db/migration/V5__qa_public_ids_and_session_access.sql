ALTER TABLE `qa_session`
    ADD COLUMN `access_token_hash` CHAR(64) NULL AFTER `account_id`;

ALTER TABLE `qa_answer`
    ADD COLUMN `public_id` CHAR(26) NULL AFTER `id`;

UPDATE `qa_answer`
SET `public_id` = UPPER(SUBSTRING(REPLACE(UUID(), '-', ''), 1, 26))
WHERE `public_id` IS NULL;

ALTER TABLE `qa_answer`
    MODIFY COLUMN `public_id` CHAR(26) NOT NULL,
    ADD UNIQUE KEY `uk_qa_answer_public_id` (`public_id`);

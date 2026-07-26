ALTER TABLE `legal_document`
    ADD COLUMN `local_json_group_code` VARCHAR(64)
        GENERATED ALWAYS AS (
            CASE
                WHEN LEFT(`group_code`, 11) = 'local-json:'
                    THEN `group_code`
                ELSE NULL
            END
        ) STORED,
    ADD UNIQUE KEY `uk_legal_document_local_json_group` (`local_json_group_code`);

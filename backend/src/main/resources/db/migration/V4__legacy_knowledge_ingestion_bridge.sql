CREATE TABLE `kb_legacy_import_link` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `legacy_document_id` BIGINT UNSIGNED NOT NULL,
    `document_id` BIGINT UNSIGNED NOT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_legacy_import_legacy` (`legacy_document_id`),
    UNIQUE KEY `uk_legacy_import_document` (`document_id`),
    CONSTRAINT `fk_legacy_import_legacy`
        FOREIGN KEY (`legacy_document_id`) REFERENCES `legal_document` (`id`) ON DELETE RESTRICT,
    CONSTRAINT `fk_legacy_import_document`
        FOREIGN KEY (`document_id`) REFERENCES `kb_document` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
COMMENT='Legacy legal document to formal knowledge document bridge';

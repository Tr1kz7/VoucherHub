CREATE TABLE IF NOT EXISTS tb_order_notification (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    voucher_id BIGINT NOT NULL,
    channel VARCHAR(16) NOT NULL,
    title VARCHAR(96) NOT NULL,
    content VARCHAR(255) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    retry_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    attempts INT UNSIGNED NOT NULL DEFAULT 0,
    published_at DATETIME(3) NULL,
    delivered_at DATETIME(3) NULL,
    read_at DATETIME(3) NULL,
    deleted_at DATETIME(3) NULL,
    last_error VARCHAR(128) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_channel (order_id, channel),
    KEY idx_notification_retry (delivered_at, retry_at, id),
    KEY idx_notification_user (user_id, channel, delivered_at, id),
    KEY idx_notification_unread (user_id, channel, read_at, delivered_at),
    KEY idx_notification_retention (channel, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 已部署的数据库需要原地升级，保留现有订单通知。
SET @notification_schema_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'tb_order_notification' AND column_name = 'deleted_at'),
    'DO 0',
    'ALTER TABLE tb_order_notification ADD COLUMN deleted_at DATETIME(3) NULL AFTER read_at, ADD INDEX idx_notification_retention (channel, created_at, id)'
);
PREPARE notification_schema_statement FROM @notification_schema_upgrade;
EXECUTE notification_schema_statement;
DEALLOCATE PREPARE notification_schema_statement;

CREATE TABLE IF NOT EXISTS tb_shop_follow (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    shop_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_user_shop (user_id, shop_id),
    KEY idx_shop_user (shop_id, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tb_notification_email (
    user_id BIGINT NOT NULL PRIMARY KEY,
    email VARCHAR(254) NOT NULL,
    binding_id CHAR(36) NOT NULL,
    live BOOLEAN NOT NULL,
    verified_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_verified_email (email, live)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 外部投递使用业务事件和收件人去重，不保存验证码、手机号或收件地址。
CREATE TABLE IF NOT EXISTS tb_notification_task (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    template VARCHAR(48) NOT NULL,
    business_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    follow_id BIGINT NULL,
    binding_id CHAR(36) NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    retry_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    finished_at DATETIME(3) NULL,
    last_error VARCHAR(96) NULL,
    sms_request_id VARCHAR(80) NULL,
    UNIQUE KEY uk_template_event_user (template, business_id, user_id),
    KEY idx_pending (template, state, retry_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @sms_schema_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'tb_notification_task' AND column_name = 'sms_request_id'),
    'DO 0',
    'ALTER TABLE tb_notification_task ADD COLUMN sms_request_id VARCHAR(80) NULL'
);
PREPARE sms_schema_statement FROM @sms_schema_upgrade;
EXECUTE sms_schema_statement;
DEALLOCATE PREPARE sms_schema_statement;

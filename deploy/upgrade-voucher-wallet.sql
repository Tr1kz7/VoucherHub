-- 仅供从旧支付表结构升级到免费领券的 MySQL 8.0.16+ 实例使用，不随应用启动执行。
-- 全新环境使用 hmdp.sql。已有 claim_slot、valid_until 的环境不要重复执行。
-- 先备份 MySQL 和 Redis，暂停写入，等待 MQ 和 seckill:reserved:orders 清空后停服。
-- 从 mysql 客户端在目标库执行 SOURCE deploy/upgrade-voucher-wallet.sql。
-- 如有旧秒杀订单，先核实全是要保留的免费领取，再在同一会话显式执行
-- SET @confirm_legacy_free_claims = 1; 后重新运行本脚本。不会自动删除任何历史订单。
-- 不迁移付款或退款记录。先单独处置这些记录，并核对 Redis 库存与用户集合。
-- 新表复制完成后原子换表，旧表以 _before_wallet 后缀保留。恢复写入前核对行数。
-- 如需在恢复写入前回退，停服后用一条 RENAME TABLE 将新表移开并换回两张旧表。
DROP PROCEDURE IF EXISTS upgrade_voucher_wallet;
DELIMITER //
CREATE PROCEDURE upgrade_voucher_wallet()
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_schema = DATABASE() AND table_name = 'tb_voucher_order'
                 AND column_name = 'claim_slot') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Wallet schema already present or incompatible';
    END IF;
    IF EXISTS (SELECT 1 FROM tb_voucher_order o LEFT JOIN tb_voucher v ON v.id = o.voucher_id
               WHERE o.status <> 1 OR o.pay_type <> 1 OR o.pay_time IS NOT NULL
                  OR o.use_time IS NOT NULL OR o.refund_time IS NOT NULL
                  OR v.id IS NULL OR v.type <> 1) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Review legacy orders before migrating';
    END IF;
    IF EXISTS (SELECT 1 FROM tb_voucher_order) AND COALESCE(@confirm_legacy_free_claims, 0) <> 1 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Confirm legacy claims explicitly before migrating';
    END IF;

    CREATE TABLE tb_voucher_wallet_new LIKE tb_voucher;
    ALTER TABLE tb_voucher_wallet_new
        DROP COLUMN pay_value,
        MODIFY status TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '1 上架，2 下架',
        ADD COLUMN valid_until DATETIME NULL COMMENT '使用截止时间，NULL 表示长期有效',
        ADD COLUMN normal_stock INT UNSIGNED NULL COMMENT '普通券库存，NULL 表示不限量',
        ADD CHECK (status IN (1,2)), ADD CHECK (type IN (0,1));
    -- 原来已过期的券保持下架，防止重新开放领取。
    INSERT INTO tb_voucher_wallet_new
        (id, shop_id, title, sub_title, rules, actual_value, type, status, create_time, update_time)
        SELECT id, shop_id, title, sub_title, rules, actual_value, type, IF(status = 3, 2, status),
               create_time, update_time FROM tb_voucher;

    CREATE TABLE tb_voucher_order_wallet_new LIKE tb_voucher_order;
    ALTER TABLE tb_voucher_order_wallet_new
        DROP COLUMN pay_type, DROP COLUMN pay_time, DROP COLUMN refund_time,
        MODIFY user_id BIGINT UNSIGNED NOT NULL COMMENT '领券用户',
        MODIFY voucher_id BIGINT UNSIGNED NOT NULL COMMENT '优惠券编号',
        MODIFY status TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '1 已领取，2 已核销，3 已退券，4 已过期',
        MODIFY create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '领取时间',
        ADD COLUMN return_time TIMESTAMP NULL COMMENT '退券时间',
        ADD COLUMN claim_slot TINYINT GENERATED ALWAYS AS (IF(status = 3, NULL, 1)) VIRTUAL,
        ADD COLUMN return_pending TINYINT NOT NULL DEFAULT 0,
        ADD CHECK (status IN (1,2,3,4)),
        ADD CHECK ((status = 2) = (use_time IS NOT NULL)),
        ADD CHECK ((status = 3) = (return_time IS NOT NULL)),
        ADD CHECK (return_pending = 0 OR (return_pending = 1 AND status = 3)),
        ADD INDEX idx_wallet (user_id, status, create_time),
        ADD INDEX idx_voucher_status (voucher_id, status),
        ADD INDEX idx_return_pending (return_pending, update_time),
        DROP INDEX uk_user_voucher,
        ADD UNIQUE INDEX uk_user_voucher (user_id, voucher_id, claim_slot);
    INSERT INTO tb_voucher_order_wallet_new (id, user_id, voucher_id, create_time, update_time)
        SELECT id, user_id, voucher_id, create_time, update_time FROM tb_voucher_order;

    RENAME TABLE tb_voucher TO tb_voucher_before_wallet,
                 tb_voucher_wallet_new TO tb_voucher,
                 tb_voucher_order TO tb_voucher_order_before_wallet,
                 tb_voucher_order_wallet_new TO tb_voucher_order;
END//
DELIMITER ;
CALL upgrade_voucher_wallet();
DROP PROCEDURE upgrade_voucher_wallet;

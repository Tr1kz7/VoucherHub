package com.hmdp.service.impl;

import com.hmdp.constant.RedisConstants;
import com.hmdp.dto.Result;
import com.hmdp.exception.BusinessException;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.List;

@Slf4j
@Service
public class VoucherReturnService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> release = new DefaultRedisScript<>();

    public VoucherReturnService(JdbcTemplate jdbc, TransactionTemplate transactions, StringRedisTemplate redis) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.redis = redis;
        release.setLocation(new ClassPathResource("return_seckill.lua"));
        release.setResultType(Long.class);
    }

    public Result returnVoucher(long orderId) {
        long userId = UserHolder.getUser().getId();
        List<Long> ids = jdbc.queryForList("SELECT voucher_id FROM tb_voucher_order WHERE id = ? AND user_id = ?",
                Long.class, orderId, userId);
        if (ids.isEmpty()) return Result.fail("未找到可退的优惠券");
        long voucherId = ids.get(0);
        Boolean seckill = transactions.execute(tx -> {
            // 和普通券领取保持相同加锁顺序，先券后订单。
            Integer type = jdbc.queryForObject("SELECT type FROM tb_voucher WHERE id = ? FOR UPDATE",
                    Integer.class, voucherId);
            boolean flash = Integer.valueOf(1).equals(type);
            int changed = jdbc.update("UPDATE tb_voucher_order SET status = 3, return_time = NOW(), return_pending = ? "
                            + "WHERE id = ? AND user_id = ? AND voucher_id = ? AND status = 1 "
                            + "AND EXISTS (SELECT 1 FROM tb_voucher v WHERE v.id = voucher_id "
                            + "AND (v.valid_until IS NULL OR v.valid_until > NOW()))",
                    flash ? 1 : 0, orderId, userId, voucherId);
            if (changed == 0) {
                Integer status = jdbc.queryForObject("SELECT status FROM tb_voucher_order WHERE id = ? "
                        + "AND user_id = ? FOR UPDATE", Integer.class, orderId, userId);
                if (!Integer.valueOf(3).equals(status)) throw new BusinessException("只能退回本人有效期内未使用的券");
                return flash;
            }
            if (flash) {
                if (jdbc.update("UPDATE tb_seckill_voucher SET stock = stock + 1 WHERE voucher_id = ?", voucherId) != 1) {
                    throw new BusinessException("活动库存不存在，退券未完成");
                }
            } else {
                jdbc.update("UPDATE tb_voucher SET normal_stock = normal_stock + 1 "
                        + "WHERE id = ? AND normal_stock IS NOT NULL", voucherId);
            }
            return flash;
        });
        // 数据库提交后再开放重新抢领。同步失败时由定时任务重试。
        boolean pending = Boolean.TRUE.equals(seckill) && !syncReturn(orderId);
        return Result.ok(pending);
    }

    @Scheduled(initialDelay = 15000, fixedDelay = 15000)
    public void retryReturns() {
        for (Long id : jdbc.queryForList("SELECT id FROM tb_voucher_order WHERE return_pending = 1 "
                + "ORDER BY update_time LIMIT 32", Long.class)) {
            syncReturn(id);
        }
    }

    private boolean syncReturn(long orderId) {
        try {
            return Boolean.TRUE.equals(transactions.execute(tx -> {
                List<long[]> tasks = jdbc.query("SELECT user_id, voucher_id FROM tb_voucher_order "
                                + "WHERE id = ? AND status = 3 AND return_pending = 1 FOR UPDATE",
                        (rs, row) -> new long[]{rs.getLong(1), rs.getLong(2)}, orderId);
                if (tasks.isEmpty()) return true;
                String user = Long.toString(tasks.get(0)[0]);
                String voucher = Long.toString(tasks.get(0)[1]);
                Long result = redis.execute(release, Arrays.asList(RedisConstants.SECKILL_STOCK_KEY + voucher,
                        RedisConstants.SECKILL_ORDER_KEY + voucher, RedisConstants.SECKILL_OWNER_KEY + voucher,
                        RedisConstants.SECKILL_RESERVED_ORDERS_KEY), user, Long.toString(orderId), voucher);
                if (result == null || result < 0) {
                    jdbc.update("UPDATE tb_voucher_order SET update_time = NOW() WHERE id = ?", orderId);
                    log.warn("抢领库存暂不可用，退券等待重试，orderId={}", orderId);
                    return false;
                }
                jdbc.update("UPDATE tb_voucher_order SET return_pending = 0 WHERE id = ?", orderId);
                return true;
            }));
        } catch (RuntimeException e) {
            log.warn("退券库存同步待重试，orderId={}", orderId, e);
            return false;
        }
    }
}

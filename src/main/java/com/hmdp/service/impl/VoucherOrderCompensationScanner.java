package com.hmdp.service.impl;

import com.hmdp.constant.RedisConstants;
import com.hmdp.entity.VoucherOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Redis 预扣订单扫描器。
 *
 * 用 ZSet 记录预扣时间，定期扫描长时间没有被正常消费者确认的订单。
 * 这条链路用于兜住服务宕机、消息丢失感知不及时、消费者异常等导致的中间状态。
 */
@Slf4j
@Component
public class VoucherOrderCompensationScanner {

    private static final long RESERVED_ORDER_TIMEOUT_MILLIS = TimeUnit.MINUTES.toMillis(1);
    private static final long SCAN_BATCH_SIZE = 50L;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private VoucherOrderCompensationService voucherOrderCompensationService;

    /**
     * 定时扫描超时未确认的 Redis 预扣订单。
     *
     * 只处理超过保护时间的 ZSet 记录，避免主消费者还在正常落库时被扫描器提前介入。
     */
    @Scheduled(fixedDelay = 30000)
    public void scanTimeoutReservedOrders() {
        long maxScore = System.currentTimeMillis() - RESERVED_ORDER_TIMEOUT_MILLIS;
        // 只扫描超过保护时间的预扣记录，给正常 RocketMQ 消费留出足够时间，避免刚创建的订单被提前回滚。
        Set<String> members = stringRedisTemplate.opsForZSet().rangeByScore(
                RedisConstants.SECKILL_RESERVED_ORDERS_KEY,
                0,
                maxScore,
                0,
                SCAN_BATCH_SIZE
        );
        if (members == null || members.isEmpty()) {
            return;
        }
        for (String member : members) {
            handleReservedOrder(member);
        }
    }

    /**
     * 处理单条预扣记录。
     *
     * 扫描器的策略是先补单，补单后仍确认没有数据库订单时再回滚库存，
     * 这样可以优先保证用户已经抢到券的订单尽量闭环。
     */
    private void handleReservedOrder(String member) {
        try {
            VoucherOrder voucherOrder = voucherOrderCompensationService.parseReservedOrder(member);
            // 扫描器先尝试补单，只有补单后仍确认没有数据库订单时才回滚 Redis 预扣库存。
            boolean madeUp = voucherOrderCompensationService.makeUpOrRollbackReservedOrder(voucherOrder);
            if (madeUp) {
                log.info("秒杀预扣订单补单完成，orderId={}", voucherOrder.getId());
            } else {
                log.warn("秒杀预扣订单补单失败，已回滚 Redis 预扣库存，member={}", member);
            }
        } catch (Exception e) {
            // 单条异常不能影响整批扫描，避免一个坏数据把后面的预扣订单全部堵住。
            log.error("处理秒杀预扣订单异常，member={}", member, e);
        }
    }
}

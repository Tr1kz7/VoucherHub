package com.hmdp.service.impl;

import com.hmdp.constant.RedisConstants;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.OrderCreateResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.Collections;
import java.util.function.Supplier;

/**
 * 秒杀订单补偿服务。
 *
 * Redis 预扣成功后，订单最终落库依赖 RocketMQ 消费者。如果服务、RocketMQ 或数据库中途异常，
 * 这里负责根据 Redis 中的预扣凭证做补单或回滚，避免 Redis 库存和数据库订单长期不一致。
 */
@Slf4j
@Service
public class VoucherOrderCompensationService {

    private static final String RESERVED_ORDER_SEPARATOR = ":";
    private static final DefaultRedisScript<Long> ROLLBACK_SECKILL_SCRIPT;

    static {
        ROLLBACK_SECKILL_SCRIPT = new DefaultRedisScript<>();
        ROLLBACK_SECKILL_SCRIPT.setLocation(new ClassPathResource("rollback_seckill.lua"));
        ROLLBACK_SECKILL_SCRIPT.setResultType(Long.class);
    }

    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private IVoucherOrderService voucherOrderService;
    @Autowired
    private RedissonClient redissonClient;

    void setStringRedisTemplate(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    void setVoucherOrderService(IVoucherOrderService voucherOrderService) {
        this.voucherOrderService = voucherOrderService;
    }

    /**
     * 构造 Redis 预扣订单的 ZSet 成员值。
     *
     * 成员里包含 orderId、userId、voucherId，后续扫描器即使只有 Redis 记录，
     * 也能还原出补单或回滚所需的完整订单身份。
     */
    public String buildReservedOrderMember(VoucherOrder voucherOrder) {
        // 预扣凭证必须同时包含订单、用户和券，补偿时才能准确恢复一人一单标记和对应券库存。
        return voucherOrder.getId() + RESERVED_ORDER_SEPARATOR
                + voucherOrder.getUserId() + RESERVED_ORDER_SEPARATOR
                + voucherOrder.getVoucherId();
    }

    /**
     * 解析 Redis 预扣订单成员值。
     *
     * 解析失败说明 Redis 中存在脏数据，调用方会捕获异常并跳过该条，
     * 避免一条坏记录阻塞整批补偿扫描。
     */
    public VoucherOrder parseReservedOrder(String member) {
        String[] fields = member.split(RESERVED_ORDER_SEPARATOR);
        if (fields.length != 3) {
            throw new IllegalArgumentException("预扣订单格式错误：" + member);
        }
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(Long.valueOf(fields[0]));
        voucherOrder.setUserId(Long.valueOf(fields[1]));
        voucherOrder.setVoucherId(Long.valueOf(fields[2]));
        return voucherOrder;
    }

    /**
     * 判断指定订单的 Redis 预扣凭证是否仍然存在。
     *
     * 这是补单和迟到消息消费前的安全检查，凭证不存在时不能再创建数据库订单。
     */
    public boolean hasReservedOrder(VoucherOrder voucherOrder) {
        // 消费者在落库前确认预扣凭证仍存在，防止补偿任务已经回滚后，迟到消息又把数据库库存扣掉。
        Double score = stringRedisTemplate.opsForZSet().score(
                RedisConstants.SECKILL_RESERVED_ORDERS_KEY,
                buildReservedOrderMember(voucherOrder)
        );
        return score != null;
    }

    /**
     * 清理 Redis 预扣订单凭证。
     *
     * 只有确认数据库订单已经存在后才调用，表示 Redis 预扣状态已经和数据库订单闭环。
     */
    public void clearReservedOrder(VoucherOrder voucherOrder) {
        // 数据库订单已经确认后删除预扣凭证，后续扫描任务就不会再把这笔订单当成异常订单处理。
        stringRedisTemplate.opsForZSet().remove(
                RedisConstants.SECKILL_RESERVED_ORDERS_KEY,
                buildReservedOrderMember(voucherOrder)
        );
    }

    /** 死信也走相同的终止流程，不根据订单缺失直接归还库存。 */
    public void rollbackReservedOrder(VoucherOrder order) {
        terminate(order, "FAILED");
    }

    protected void terminate(VoucherOrder order, String reason) {
        Long changed = stringRedisTemplate.execute(ROLLBACK_SECKILL_SCRIPT, Collections.emptyList(),
                order.getVoucherId().toString(), order.getUserId().toString(),
                buildReservedOrderMember(order), reason);
        if (changed == null) throw new IllegalStateException("预扣终止结果未知");
        if (changed == 1) {
            log.warn("秒杀预扣已终止，等待库存校准，voucherId={}，orderId={}，reason={}",
                    order.getVoucherId(), order.getId(), reason);
        }
    }

    public boolean confirmConsumedOrder(VoucherOrder order) {
        return executeWithUserVoucherLock(order, () -> settle(order, false));
    }

    public boolean makeUpOrRollbackReservedOrder(VoucherOrder order) {
        return executeWithUserVoucherLock(order, () -> settle(order, false));
    }

    public boolean rollbackDeadLetterOrder(VoucherOrder order) {
        return executeWithUserVoucherLock(order, () -> settle(order, true));
    }

    /** 返回值仅表示订单是否存在。业务拒绝和过期消息都已处理完毕，只有异常需要重试。 */
    private boolean settle(VoucherOrder order, boolean deadLetter) {
        if (existsVoucherOrder(order)) {
            clearReservedOrder(order);
            return true;
        }
        if (!hasReservedOrder(order)) return false;
        if (deadLetter) {
            rollbackReservedOrder(order);
            return false;
        }
        // 事务通过代理返回后才确认。异常直接向上传播，不能把提交结果未知当成库存不足。
        OrderCreateResult result = createVoucherOrder(order);
        switch (result) {
            case SUCCESS:
            case ALREADY_EXISTS:
                clearReservedOrder(order);
                return true;
            case OUT_OF_STOCK:
                terminate(order, "SOLD_OUT");
                return false;
            case DUPLICATE_ORDER:
                terminate(order, "DUPLICATE");
                return false;
            case VOUCHER_NOT_FOUND:
                terminate(order, "CLOSED");
                return false;
            default:
                throw new IllegalStateException("未处理的订单结果 " + result);
        }
    }

    /**
     * 按用户和优惠券维度串行执行订单补偿动作。
     *
     * 正常消费、补单扫描、死信回滚对同一用户和同一张券使用同一把锁。
     * 同一用户抢领不同优惠券时，各自使用独立的锁。
     */
    protected boolean executeWithUserVoucherLock(VoucherOrder voucherOrder, Supplier<Boolean> action) {
        Long userId = voucherOrder.getUserId();
        Long voucherId = voucherOrder.getVoucherId();
        RLock lock = redissonClient.getLock("lock:order:" + userId + ":" + voucherId);
        boolean locked = lock.tryLock();
        if (!locked) {
            // 当前任务先失败退出，交给 RocketMQ 重试或扫描器下一轮再处理。
            throw new IllegalStateException("秒杀订单正在处理中，userId=" + userId + "，voucherId=" + voucherId);
        }
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 查询数据库中是否已经存在指定秒杀订单。
     *
     * 用订单 id、用户 id、券 id 三个条件一起确认，避免只按用户和券误判其他历史订单。
     */
    protected boolean existsVoucherOrder(VoucherOrder voucherOrder) {
        return voucherOrderService.query()
                .eq("id", voucherOrder.getId())
                .eq("user_id", voucherOrder.getUserId())
                .eq("voucher_id", voucherOrder.getVoucherId())
                .count() > 0;
    }

    /**
     * 创建数据库秒杀订单。
     *
     * 实际扣减数据库库存和保存订单仍复用原有事务方法，保证正常消费和补单路径规则一致。
     */
    protected OrderCreateResult createVoucherOrder(VoucherOrder voucherOrder) {
        return voucherOrderService.createVoucherOrder(voucherOrder);
    }
}

package com.hmdp.service.impl;

import com.hmdp.constant.RedisConstants;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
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

    /**
     * 回滚 Redis 预扣库存和一人一单标记。
     *
     * 用 Lua 原子执行，避免死信消费者和定时扫描同时处理同一订单时重复恢复库存。
     */
    public void rollbackReservedOrder(VoucherOrder voucherOrder) {
        // Redis 回滚必须走 Lua 原子完成：删除预扣凭证、恢复库存、移除用户购买标记要么一起成功，要么一起不做。
        stringRedisTemplate.execute(
                ROLLBACK_SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherOrder.getVoucherId().toString(),
                voucherOrder.getUserId().toString(),
                buildReservedOrderMember(voucherOrder)
        );
    }

    /**
     * 确认正常 RocketMQ 消费到的订单是否成功落库。
     *
     * 如果数据库已有订单则清理预扣凭证；如果订单未落库但预扣凭证存在，则尝试创建订单；
     * 如果预扣凭证已经不存在，说明补偿任务已经处理过，当前迟到消息不能再落库。
     */
    public boolean confirmConsumedOrder(VoucherOrder voucherOrder) {
        // 同一用户对同一张券的消费和补偿串行处理，避免落库与回滚交叉执行。
        return executeWithUserVoucherLock(voucherOrder, () -> doConfirmConsumedOrder(voucherOrder));
    }

    /**
     * 执行正常消费确认的具体业务分支。
     *
     * 外层方法已经拿到用户和优惠券对应的锁，这里只处理订单与预扣凭证的状态转换。
     */
    private boolean doConfirmConsumedOrder(VoucherOrder voucherOrder) {
        if (existsVoucherOrder(voucherOrder)) {
            // RocketMQ 至少一次投递可能带来重复消息，数据库已经有订单时只清理预扣凭证即可。
            clearReservedOrder(voucherOrder);
            return true;
        }
        if (!hasReservedOrder(voucherOrder)) {
            // 预扣凭证不存在且数据库也没有订单，说明补偿任务已经回滚，迟到消息不能再创建订单。
            log.warn("秒杀订单预扣凭证已不存在，跳过迟到消息，orderId={}", voucherOrder.getId());
            return false;
        }
        createVoucherOrder(voucherOrder);
        if (existsVoucherOrder(voucherOrder)) {
            // 只有确认数据库真的落库成功后才删除预扣凭证，避免 createVoucherOrder 内部失败但消息被误认为成功。
            clearReservedOrder(voucherOrder);
            return true;
        }
        return false;
    }

    /**
     * 对扫描到的超时预扣订单执行补单或回滚。
     *
     * 这是定时扫描器的主入口，优先补单，补单仍失败时才释放 Redis 预扣库存。
     */
    public boolean makeUpOrRollbackReservedOrder(VoucherOrder voucherOrder) {
        // 扫描器和主消费者共用同一把锁，防止订单刚在创建时又被扫描器判定为超时预扣。
        return executeWithUserVoucherLock(voucherOrder, () -> doMakeUpOrRollbackReservedOrder(voucherOrder));
    }

    /**
     * 执行扫描补偿的具体业务分支。
     *
     * 补单前会再次确认预扣凭证仍存在，防止扫描器拿到旧快照后错误处理已经被其他任务回滚的订单。
     */
    private boolean doMakeUpOrRollbackReservedOrder(VoucherOrder voucherOrder) {
        if (existsVoucherOrder(voucherOrder)) {
            // 数据库已有订单，说明主消费者已经成功过，只需要清理遗留的 Redis 预扣记录。
            clearReservedOrder(voucherOrder);
            return true;
        }
        if (!hasReservedOrder(voucherOrder)) {
            // 预扣凭证已经被其他消费者或补偿任务删除，当前扫描快照过期，不能再补单或回滚。
            log.warn("秒杀预扣凭证已被处理，跳过补单扫描，orderId={}", voucherOrder.getId());
            return false;
        }
        createVoucherOrder(voucherOrder);
        if (existsVoucherOrder(voucherOrder)) {
            // 补单成功后清理预扣记录，避免扫描器下一轮重复处理同一笔订单。
            clearReservedOrder(voucherOrder);
            return true;
        }
        // 补单仍未产生数据库订单，说明这笔预扣已经无法闭环，需要回滚 Redis 库存和一人一单标记。
        rollbackReservedOrder(voucherOrder);
        return false;
    }

    /**
     * 处理 RocketMQ 死信订单。
     *
     * 死信表示正常消费已经多次失败，所以这里不再主动补单；
     * 数据库没有订单时直接回滚 Redis 预扣，避免库存长期被占用。
     */
    public boolean rollbackDeadLetterOrder(VoucherOrder voucherOrder) {
        // 死信处理也要先进同一把锁，避免主消费者最后一次重试正在落库时被提前回滚 Redis 预扣。
        return executeWithUserVoucherLock(voucherOrder, () -> doRollbackDeadLetterOrder(voucherOrder));
    }

    /**
     * 执行死信订单兜底的具体业务分支。
     *
     * 先查数据库是为了防止某次重试其实已经落库成功，死信到达后不能把已经成功的订单回滚掉。
     */
    private boolean doRollbackDeadLetterOrder(VoucherOrder voucherOrder) {
        if (existsVoucherOrder(voucherOrder)) {
            // 消息进入死信队列前可能已经有某次重试落库成功，不能因为死信记录再回滚库存。
            clearReservedOrder(voucherOrder);
            return true;
        }
        // 死信消息代表主消费者多次重试仍失败，此时不再继续创建订单，直接释放 Redis 预扣资源。
        rollbackReservedOrder(voucherOrder);
        return false;
    }

    /**
     * 按用户和优惠券维度串行执行订单补偿动作。
     *
     * 正常消费、补单扫描、死信回滚对同一用户和同一张券使用同一把锁。
     * 同一用户抢购不同优惠券时，各自使用独立的锁。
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
    protected void createVoucherOrder(VoucherOrder voucherOrder) {
        voucherOrderService.createVoucherOrder(voucherOrder);
    }
}

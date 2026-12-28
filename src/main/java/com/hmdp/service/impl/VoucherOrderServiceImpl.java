package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.conditions.query.QueryChainWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.constant.RedisConstants;
import com.hmdp.dto.Result;
import com.hmdp.dto.VoucherOrderReceipt;
import com.hmdp.entity.Voucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.notification.OrderNotificationService;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.IVoucherService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 优惠券订单服务。
 *
 * 秒杀请求线程负责生成订单号并发送 RocketMQ 事务消息；本地事务执行 Lua 脚本完成
 * Redis 库存预扣和一人一单校验，消息提交后由消费者异步创建数据库订单。
 */
@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {
    private static final int NORMAL_VOUCHER_TYPE = 0;
    private static final int ON_SALE_STATUS = 1;
    private static final int ORDER_CLAIMED = 1;

    @Autowired
    private OrderNotificationService orderNotifications;

    // 生产者和消费者共用同一个 topic 常量，避免字符串写错导致消息发出后无人消费。
    public static final String VOUCHER_ORDER_TOPIC = "voucher-order-topic";
    // 主消费者组为 group1，因此 RocketMQ 自动生成的死信 topic 就是 %DLQ%group1。
    public static final String VOUCHER_ORDER_CONSUMER_GROUP = "group1";
    public static final String VOUCHER_ORDER_DEAD_LETTER_TOPIC = "%DLQ%" + VOUCHER_ORDER_CONSUMER_GROUP;
    public static final String VOUCHER_ORDER_DLQ_CONSUMER_GROUP = "group1-dlq";
    // 下面三个 header 用于 RocketMQ 事务回查；回查时 payload 不一定还能保持 VoucherOrder 类型。
    public static final String ORDER_ID_HEADER = "orderId";
    public static final String USER_ID_HEADER = "userId";
    public static final String VOUCHER_ID_HEADER = "voucherId";

    // 秒杀资格判断脚本：负责 Redis 库存校验、一人一单校验和库存预扣。
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    // 事务监听器执行本地事务，Controller 线程负责返回结果；这里用订单 id 临时传递失败原因。
    private static final Map<Long, String> SECKILL_FAIL_MESSAGES = new ConcurrentHashMap<>();

    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    @Autowired
    private ISeckillVoucherService seckillVoucherService;
    @Autowired
    private IVoucherService voucherService;
    @Autowired
    private RedisIdWorker redisIdWorker;
    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private RocketMQTemplate rocketMQTemplate;

    @Override
    @Transactional
    public Result orderNormalVoucher(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        // 锁住券记录，一次事务内完成订单去重和库存扣减。
        Voucher voucher = voucherService.query()
                // 不限量券的库存为 NULL，保留主键才能区分它和查无此券。
                .select("id", "normal_stock")
                .eq("id", voucherId)
                .eq("type", NORMAL_VOUCHER_TYPE)
                .eq("status", ON_SALE_STATUS)
                .apply("(valid_until IS NULL OR valid_until > NOW())")
                .last("FOR UPDATE")
                .one();
        if (voucher == null) {
            return Result.fail("普通券不存在、已下架或已过期");
        }
        Integer stock = voucher.getNormalStock();
        QueryChainWrapper<VoucherOrder> userOrder = query().eq("user_id", userId).eq("voucher_id", voucherId)
                .eq("claim_slot", 1);
        VoucherOrder existing = userOrder.one();
        if (existing != null) {
            return existingNormalClaim(existing, stock);
        }
        if (stock != null && stock <= 0) {
            return Result.fail("优惠券库存不足");
        }

        VoucherOrder order = new VoucherOrder()
                .setId(IdWorker.getId())
                .setUserId(userId)
                .setVoucherId(voucherId)
                .setStatus(ORDER_CLAIMED);
        try {
            if (!save(order)) {
                throw new IllegalStateException("普通券订单保存失败");
            }
        } catch (DuplicateKeyException duplicate) {
            // 唯一索引处理并发下单，锁定读可以取得另一笔事务刚提交的订单。
            existing = userOrder.last("FOR SHARE").one();
            if (existing == null) {
                throw duplicate;
            }
            return existingNormalClaim(existing, stock);
        }
        if (stock != null) {
            boolean reserved = voucherService.update()
                    .setSql("normal_stock = normal_stock - 1")
                    .eq("id", voucherId)
                    .gt("normal_stock", 0)
                    .update();
            if (!reserved) {
                throw new IllegalStateException("普通券库存扣减失败");
            }
            stock--;
        }
        orderNotifications.recordNormalOrderCreated(order);
        return Result.ok(new VoucherOrderReceipt(order.getId().toString(), order.getStatus(), stock));
    }

    private Result existingNormalClaim(VoucherOrder order, Integer stock) {
        return Result.ok(new VoucherOrderReceipt(order.getId().toString(), order.getStatus(), stock));
    }

    /**
     * 处理用户抢领秒杀券请求。
     *
     * 请求线程只生成订单号并发送 RocketMQ 事务消息，真正的资格校验和 Redis 预扣在本地事务回调中完成。
     */
    @Override
    public Result seckillVoucher(Long voucherId) {
        // 当前线程里的用户来自登录拦截器，秒杀下单必须基于当前登录用户。
        Long userId = UserHolder.getUser().getId();
        if (!baseMapper.isSeckillOpen(voucherId)) {
            return Result.fail("抢领活动未开始、已结束或已下架");
        }
        // 先生成订单 id，后续 RocketMQ 消息、Redis 预扣、数据库落库都使用同一个 id。
        long orderId = redisIdWorker.nextId("order:");

        // 构造即将发送到 RocketMQ 的订单消息，真正落库由消费者异步完成。
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(orderId);
        voucherOrder.setUserId(userId);
        voucherOrder.setVoucherId(voucherId);

        // 发送事务消息：RocketMQ 先保存半消息，再回调本地事务执行 Lua 校验和 Redis 预扣。
        TransactionSendResult sendResult = sendVoucherOrderInTransaction(voucherOrder);
        if (sendResult.getLocalTransactionState() == LocalTransactionState.ROLLBACK_MESSAGE) {
            // 本地事务回滚说明库存不足、重复下单或 Lua 执行失败，直接返回失败原因。
            return Result.fail(getAndRemoveSeckillFailMessage(orderId));
        }
        // 本地事务提交后，消费者才能收到消息并异步创建数据库订单。
        return Result.ok(orderId);
    }

    /**
     * 发送秒杀订单事务消息。
     *
     * RocketMQ 会先保存半消息，再执行本地 Lua 事务；只有 Lua 返回成功，订单消息才会提交给消费者。
     */
    public TransactionSendResult sendVoucherOrderInTransaction(VoucherOrder voucherOrder) {
        // 发送半消息后，RocketMQ 会回调本地事务监听器执行 Lua；提交后消费者才能收到订单。
        Message<VoucherOrder> message = MessageBuilder.withPayload(voucherOrder)
                // 订单关键字段写入 header，保证事务回查时即使 payload 被序列化也能还原订单身份。
                .setHeader(ORDER_ID_HEADER, voucherOrder.getId())
                .setHeader(USER_ID_HEADER, voucherOrder.getUserId())
                .setHeader(VOUCHER_ID_HEADER, voucherOrder.getVoucherId())
                .build();
        // 第三个参数会原样传给 executeLocalTransaction，用来执行本地 Lua 事务。
        return rocketMQTemplate.sendMessageInTransaction(VOUCHER_ORDER_TOPIC, message, voucherOrder);
    }

    /**
     * 执行 Redis 秒杀预扣脚本。
     *
     * Lua 中一次性完成库存校验、一人一单校验、库存预扣和预扣凭证写入，避免高并发下状态被拆开。
     */
    public Long executeSeckillScript(VoucherOrder voucherOrder) {
        // Lua 脚本在 Redis 内原子执行，避免高并发下库存校验和一人一单校验被打断。
        return stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                // 当前脚本只使用 ARGV，不需要 KEYS；所有 key 在脚本内部按业务前缀拼接。
                Collections.emptyList(),
                voucherOrder.getVoucherId().toString(),
                voucherOrder.getUserId().toString(),
                voucherOrder.getId().toString(),
                String.valueOf(System.currentTimeMillis())
        );
    }

    /**
     * 查询 Redis 中是否存在该用户的预扣领取标记。
     *
     * 事务消息回查时只能读状态，不能重新执行秒杀 Lua，避免 RocketMQ 回查造成二次扣库存。
     */
    public Boolean hasReservedOrderInRedis(VoucherOrder voucherOrder) {
        // 事务回查只能读取预扣结果，不能再次执行 Lua，否则可能重复扣减库存。
        // 退券重领会复用用户标记，必须确认当前持有者对应的是本次订单。
        String ownerKey = RedisConstants.SECKILL_OWNER_KEY + voucherOrder.getVoucherId();
        Object owner = stringRedisTemplate.opsForHash().get(ownerKey, voucherOrder.getUserId().toString());
        return voucherOrder.getId().toString().equals(owner);
    }

    /**
     * 记录秒杀本地事务失败原因。
     *
     * 事务监听器和接口线程通过订单 id 临时传递失败信息，便于接口返回库存不足或重复领取。
     */
    public static void recordSeckillFailMessage(Long orderId, Long result) {
        // 事务监听器和请求线程不在同一个调用栈里，用订单 id 临时保存失败原因给接口返回。
        SECKILL_FAIL_MESSAGES.put(orderId, result != null && result == 1 ? "库存不足" : "不能重复领取");
    }

    /**
     * 读取并删除秒杀失败原因。
     *
     * 失败原因只给本次接口响应使用一次，取出后立刻删除，避免内存里的临时状态长期堆积。
     */
    private String getAndRemoveSeckillFailMessage(Long orderId) {
        // 失败原因只需要返回一次，取出后立即删除，避免长期占用内存。
        String message = SECKILL_FAIL_MESSAGES.remove(orderId);
        return message == null ? "领取失败" : message;
    }

    /**
     * 创建数据库秒杀订单。
     *
     * Redis 只负责提前挡住超卖和重复请求，数据库这里仍要做最终校验和库存扣减，
     * 防止重复消息、补单消息或极端并发导致数据库侧出现重复订单或负库存。
     * 正常消费和定时补单共用这个入口，只有本次成功创建的新订单才会写入通知任务。
     */
    @Override
    @Transactional
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        // Redis 已经做过一人一单校验，这里再查数据库兜底，防止消息重复投递造成重复订单。
        int count = query().eq("user_id", userId).eq("voucher_id", voucherOrder.getVoucherId())
                .eq("claim_slot", 1).count();
        if (count > 0) {
            log.error("不允许重复下单");
            return;
        }

        // 数据库库存再做一次乐观扣减，保证最终落库时库存不会扣成负数。
        boolean success = seckillVoucherService.update()
                // setSql 直接让数据库在原值基础上扣减，避免先查再改带来的并发覆盖问题。
                .setSql("stock = stock - 1")
                // voucher_id 定位秒杀券库存行，stock > 0 是数据库层面的最后一道库存保护。
                .eq("voucher_id", voucherOrder.getVoucherId()).gt("stock", 0)
                .update();
        if (!success) {
            log.error("库存不足");
            return;
        }

        // 库存扣减成功后保存订单，方法整体由 Spring 事务保证原子性。
        voucherOrder.setStatus(ORDER_CLAIMED);
        if (!save(voucherOrder)) {
            throw new IllegalStateException("秒杀订单保存失败");
        }
        // 待投递任务与订单在同一个事务中提交，通知记录写入失败时订单和扣减也一起回滚。
        orderNotifications.recordSeckillOrderCreated(voucherOrder);
    }
}

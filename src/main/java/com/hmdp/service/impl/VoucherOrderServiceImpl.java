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
import com.hmdp.service.OrderCreateResult;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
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

/**
 * 优惠券订单服务。
 *
 * 校准期间保留排队订单号。轮到预扣时由 RocketMQ 本地事务调用 Lua，
 * 校验资格并预扣库存，事务消息提交后消费者异步创建数据库订单。
 */
@Service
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

    private static final DefaultRedisScript<String> SECKILL_SCRIPT = new DefaultRedisScript<>();
    static {
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(String.class);
    }

    // 本地事务回调是同步的。每次发送单独保存结果，避免在静态 Map 中遗留排队或重试记录。
    static final class Attempt {
        final VoucherOrder order;
        final boolean draining;
        String result;

        Attempt(VoucherOrder order, boolean draining) {
            this.order = order;
            this.draining = draining;
        }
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

    @Override
    public Result seckillVoucher(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        if (!baseMapper.isSeckillOpen(voucherId)) {
            return Result.fail("抢领活动未开始、已结束或已下架");
        }
        VoucherOrder order = new VoucherOrder().setUserId(userId).setVoucherId(voucherId)
                .setId(redisIdWorker.nextId("order:"));
        // 校准期间直接入队。正常请求进入 MQ 后仍需再次检查，处理发送半消息时状态变化的情况。
        String result = admission(order, "CHECK");
        if ("PASS".equals(result)) {
            Attempt attempt = new Attempt(order, false);
            TransactionSendResult sent = sendVoucherOrderInTransaction(attempt);
            result = attempt.result;
            if (sent.getLocalTransactionState() == LocalTransactionState.COMMIT_MESSAGE) {
                return Result.ok(order.getId());
            }
        }
        if (result != null && result.startsWith("TICKET:")) {
            return Result.ok(Long.valueOf(result.substring(7)));
        }
        if ("SOLD_OUT".equals(result)) return Result.fail("库存不足");
        if ("DUPLICATE".equals(result)) return Result.fail("不能重复领取");
        if ("RESERVED".equals(result)) return Result.ok(order.getId());
        return Result.fail("暂时无法领取，请稍后重试");
    }

    /** 仅凭当前用户在数据库中的订单确认成功。失败记录有时限，缺失时仍按待确认处理。 */
    @Override
    public Result seckillResult(Long orderId) {
        Long userId = UserHolder.getUser().getId();
        VoucherOrder order = query().select("id", "status").eq("id", orderId).eq("user_id", userId).one();
        if (order != null) {
            return Result.ok(Integer.valueOf(ORDER_CLAIMED).equals(order.getStatus()) ? "CLAIMED" : "INACTIVE");
        }
        String reason = stringRedisTemplate.opsForValue().get(RedisConstants.SECKILL_FAILURE + userId + ":" + orderId);
        return Result.ok(reason == null ? "PENDING" : reason);
    }

    TransactionSendResult sendVoucherOrderInTransaction(Attempt attempt) {
        VoucherOrder order = attempt.order;
        Message<VoucherOrder> message = MessageBuilder.withPayload(order)
                .setHeader(ORDER_ID_HEADER, order.getId())
                .setHeader(USER_ID_HEADER, order.getUserId())
                .setHeader(VOUCHER_ID_HEADER, order.getVoucherId())
                .build();
        return rocketMQTemplate.sendMessageInTransaction(VOUCHER_ORDER_TOPIC, message, attempt);
    }

    VoucherOrder waitingHead(long voucherId) {
        String head = stringRedisTemplate.execute(SECKILL_SCRIPT, Collections.emptyList(),
                String.valueOf(voucherId), "HEAD");
        if (head == null) return null;
        String[] parts = head.split(":");
        return new VoucherOrder().setVoucherId(voucherId)
                .setId(Long.valueOf(parts[0])).setUserId(Long.valueOf(parts[1]));
    }

    String admission(VoucherOrder order, String operation) {
        return stringRedisTemplate.execute(SECKILL_SCRIPT, Collections.emptyList(),
                order.getVoucherId().toString(), operation, order.getUserId().toString(), order.getId().toString(),
                String.valueOf(System.currentTimeMillis()));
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
     * 创建数据库秒杀订单。
     *
     * Redis 只负责提前挡住超卖和重复请求，数据库这里仍要做最终校验和库存扣减，
     * 防止重复消息、补单消息或极端并发导致数据库侧出现重复订单或负库存。
     * 正常消费和定时补单共用这个入口，只有本次成功创建的新订单才会写入通知任务。
     */
    @Override
    @Transactional
    public OrderCreateResult createVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        // Redis 已经做过一人一单校验，这里再查数据库兜底，防止消息重复投递造成重复订单。
        VoucherOrder existing = query().select("id").eq("user_id", userId)
                .eq("voucher_id", voucherOrder.getVoucherId()).eq("claim_slot", 1).one();
        if (existing != null) {
            return existing.getId().equals(voucherOrder.getId())
                    ? OrderCreateResult.ALREADY_EXISTS : OrderCreateResult.DUPLICATE_ORDER;
        }

        // 数据库库存再做一次乐观扣减，保证最终落库时库存不会扣成负数。
        boolean success = seckillVoucherService.update()
                // setSql 直接让数据库在原值基础上扣减，避免先查再改带来的并发覆盖问题。
                .setSql("stock = stock - 1")
                // voucher_id 定位秒杀券库存行，stock > 0 是数据库层面的最后一道库存保护。
                .eq("voucher_id", voucherOrder.getVoucherId()).gt("stock", 0)
                .update();
        if (!success) {
            return seckillVoucherService.getById(voucherOrder.getVoucherId()) == null
                    ? OrderCreateResult.VOUCHER_NOT_FOUND : OrderCreateResult.OUT_OF_STOCK;
        }

        // 库存扣减成功后保存订单，方法整体由 Spring 事务保证原子性。
        voucherOrder.setStatus(ORDER_CLAIMED);
        if (!save(voucherOrder)) {
            throw new IllegalStateException("秒杀订单保存失败");
        }
        // 待投递任务与订单在同一个事务中提交，通知记录写入失败时订单和扣减也一起回滚。
        orderNotifications.recordSeckillOrderCreated(voucherOrder);
        return OrderCreateResult.SUCCESS;
    }
}

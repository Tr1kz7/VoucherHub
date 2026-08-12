package com.hmdp.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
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
 * 秒杀订单服务。
 *
 * 请求线程只负责生成订单号并发送 RocketMQ 事务消息；本地事务执行 Lua 脚本完成
 * Redis 库存预扣和一人一单校验，消息提交后由消费者异步创建数据库订单。
 */
@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    // 生产者和消费者共用同一个 topic 常量，避免字符串写错导致消息发出后无人消费。
    public static final String VOUCHER_ORDER_TOPIC = "voucher-order-topic";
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
    private RedisIdWorker redisIdWorker;
    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private RocketMQTemplate rocketMQTemplate;

    @Override
    public Result seckillVoucher(Long voucherId) {
        // 当前线程里的用户来自登录拦截器，秒杀下单必须基于当前登录用户。
        Long userId = UserHolder.getUser().getId();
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

    public Long executeSeckillScript(VoucherOrder voucherOrder) {
        // Lua 脚本在 Redis 内原子执行，避免高并发下库存校验和一人一单校验被打断。
        return stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                // 当前脚本只使用 ARGV，不需要 KEYS；所有 key 在脚本内部按业务前缀拼接。
                Collections.emptyList(),
                voucherOrder.getVoucherId().toString(),
                voucherOrder.getUserId().toString(),
                voucherOrder.getId().toString()
        );
    }

    public Boolean hasReservedOrderInRedis(VoucherOrder voucherOrder) {
        // 事务回查只能读取预扣结果，不能再次执行 Lua，否则可能重复扣减库存。
        String orderKey = "seckill:order:" + voucherOrder.getVoucherId();
        return stringRedisTemplate.opsForSet().isMember(orderKey, voucherOrder.getUserId().toString());
    }

    public static void recordSeckillFailMessage(Long orderId, Long result) {
        // 事务监听器和请求线程不在同一个调用栈里，用订单 id 临时保存失败原因给接口返回。
        SECKILL_FAIL_MESSAGES.put(orderId, result != null && result == 1 ? "库存不足" : "不能重复购买");
    }

    private String getAndRemoveSeckillFailMessage(Long orderId) {
        // 失败原因只需要返回一次，取出后立即删除，避免长期占用内存。
        String message = SECKILL_FAIL_MESSAGES.remove(orderId);
        return message == null ? "下单失败" : message;
    }

    @Override
    @Transactional
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        // Redis 已经做过一人一单校验，这里再查数据库兜底，防止消息重复投递造成重复订单。
        int count = query().eq("user_id", userId).eq("voucher_id", voucherOrder.getVoucherId()).count();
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
        save(voucherOrder);
    }
}

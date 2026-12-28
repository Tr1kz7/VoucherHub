package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.Message;

/**
 * RocketMQ 事务消息的本地事务监听器。
 *
 * 半消息发送成功后执行 Lua 脚本，只有 Redis 原子校验和预扣成功才提交消息。
 */
@Slf4j
@RocketMQTransactionListener
public class VoucherOrderTransactionListener implements RocketMQLocalTransactionListener {

    @Autowired
    private VoucherOrderServiceImpl voucherOrderService;

    @Override
    public RocketMQLocalTransactionState executeLocalTransaction(Message message, Object arg) {
        // arg 来自 sendMessageInTransaction 的第三个参数，保存了本次秒杀请求的订单信息。
        VoucherOrder voucherOrder = (VoucherOrder) arg;
        // 本地事务只做 Redis 层面的资格校验和预扣，不直接写数据库，缩短抢券接口耗时。
        Long result = voucherOrderService.executeSeckillScript(voucherOrder);
        if (result == null || result != 0) {
            // Lua 返回非 0 时回滚半消息，消费者不会收到这笔订单。
            VoucherOrderServiceImpl.recordSeckillFailMessage(voucherOrder.getId(), result);
            return RocketMQLocalTransactionState.ROLLBACK;
        }
        // Redis 预扣成功后提交消息，后续由消费者异步完成数据库落库。
        return RocketMQLocalTransactionState.COMMIT;
    }

    @Override
    public RocketMQLocalTransactionState checkLocalTransaction(Message message) {
        // Broker 没收到提交/回滚结果时会触发回查，这里要根据 Redis 预扣结果恢复事务状态。
        VoucherOrder voucherOrder = resolveVoucherOrder(message);
        try {
            // 回查只读 Redis 预扣标记，避免重复执行 Lua 导致库存二次扣减。
            if (Boolean.TRUE.equals(voucherOrderService.hasReservedOrderInRedis(voucherOrder))) {
                // Redis 中已有用户领取标记，说明本地事务曾经执行成功，可以提交半消息。
                return RocketMQLocalTransactionState.COMMIT;
            }
            // 查不到预扣标记，说明本地事务未完成或已失败，回滚半消息。
            return RocketMQLocalTransactionState.ROLLBACK;
        } catch (Exception e) {
            log.error("检查秒杀订单事务状态异常", e);
            // Redis 临时不可用时返回 UNKNOWN，让 RocketMQ 后续继续回查。
            return RocketMQLocalTransactionState.UNKNOWN;
        }
    }

    private VoucherOrder resolveVoucherOrder(Message message) {
        Object payload = message.getPayload();
        if (payload instanceof VoucherOrder) {
            // 正常发送路径下 payload 就是 VoucherOrder。
            return (VoucherOrder) payload;
        }
        // RocketMQ 回查时 payload 可能不是原始对象，因此从消息头还原订单关键字段。
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(Long.valueOf(message.getHeaders().get(VoucherOrderServiceImpl.ORDER_ID_HEADER).toString()));
        voucherOrder.setUserId(Long.valueOf(message.getHeaders().get(VoucherOrderServiceImpl.USER_ID_HEADER).toString()));
        voucherOrder.setVoucherId(Long.valueOf(message.getHeaders().get(VoucherOrderServiceImpl.VOUCHER_ID_HEADER).toString()));
        return voucherOrder;
    }
}

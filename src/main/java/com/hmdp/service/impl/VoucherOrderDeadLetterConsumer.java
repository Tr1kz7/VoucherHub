package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 秒杀订单死信队列消费者。
 *
 * 主消费者组 group1 多次重试仍失败后，RocketMQ 会把消息投递到 %DLQ%group1。
 * 这里负责给这类订单做最终兜底，防止 Redis 已经预扣但数据库订单一直没有落库。
 */
@Slf4j
@Component
@RocketMQMessageListener(topic = VoucherOrderServiceImpl.VOUCHER_ORDER_DEAD_LETTER_TOPIC, consumerGroup = VoucherOrderServiceImpl.VOUCHER_ORDER_DLQ_CONSUMER_GROUP)
public class VoucherOrderDeadLetterConsumer implements RocketMQListener<VoucherOrder> {

    @Autowired
    private VoucherOrderCompensationService voucherOrderCompensationService;

    /**
     * 消费主消费者组的死信消息。
     *
     * 进入死信队列说明正常消费链路已经多次失败，这里只做最终兜底：
     * 数据库已有订单就清理 Redis 预扣凭证，数据库没有订单就回滚 Redis 预扣库存。
     */
    @Override
    public void onMessage(VoucherOrder voucherOrder) {
        // 死信消息说明主消费链路已经多次失败，不再继续无限重试，直接由补偿服务判断清理或回滚。
        boolean hasDbOrder = voucherOrderCompensationService.rollbackDeadLetterOrder(voucherOrder);
        if (hasDbOrder) {
            log.info("死信订单已在数据库中存在，仅清理 Redis 预扣记录，orderId={}", voucherOrder.getId());
        } else {
            log.warn("死信订单未落库，已回滚 Redis 预扣库存，orderId={}", voucherOrder.getId());
        }
    }
}

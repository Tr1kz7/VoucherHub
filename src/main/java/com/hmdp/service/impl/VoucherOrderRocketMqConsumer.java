package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 秒杀订单 RocketMQ 消费者。
 *
 * topic 与生产者共用同一个常量，避免生产和消费配置不一致。
 */
@Slf4j
@Component
@RocketMQMessageListener(topic = VoucherOrderServiceImpl.VOUCHER_ORDER_TOPIC, consumerGroup = VoucherOrderServiceImpl.VOUCHER_ORDER_CONSUMER_GROUP)
public class VoucherOrderRocketMqConsumer implements RocketMQListener<VoucherOrder> {

    @Autowired
    private VoucherOrderCompensationService voucherOrderCompensationService;

    /**
     * 消费秒杀订单消息。
     *
     * 消息能到这里说明 RocketMQ 事务消息已经提交，Redis 已经完成库存预扣。
     * 这里不直接写散落逻辑，而是交给补偿服务统一完成落库、确认和预扣凭证清理。
     */
    @Override
    public void onMessage(VoucherOrder voucherOrder) {
        // 只有事务消息提交后才会进入这里，因此能到这里的订单已经完成 Redis 预扣。
        // 订单创建、落库确认和预扣凭证清理由补偿服务统一处理，避免正常消费和补偿扫描各写一套判断逻辑。
        if (!voucherOrderCompensationService.confirmConsumedOrder(voucherOrder)) {
            // 抛出异常让 RocketMQ 继续重试，最终仍失败时消息会进入死信队列，由死信消费者回滚 Redis 预扣。
            throw new IllegalStateException("秒杀订单未成功落库，等待 RocketMQ 重试，orderId=" + voucherOrder.getId());
        }
    }
}

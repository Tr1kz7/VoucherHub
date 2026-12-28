package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 秒杀订单 RocketMQ 消费者。
 *
 * topic 与生产者共用同一个常量，避免生产和消费配置不一致。
 */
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
        // 明确的业务失败已经终结预扣。锁冲突、数据库异常等继续抛出，由 MQ 重试。
        voucherOrderCompensationService.confirmConsumedOrder(voucherOrder);
    }
}

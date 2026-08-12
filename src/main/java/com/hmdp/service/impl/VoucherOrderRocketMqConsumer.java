package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 秒杀订单 RocketMQ 消费者。
 *
 * topic 与生产者共用同一个常量，避免生产和消费配置不一致。
 */
@Slf4j
@Component
@RocketMQMessageListener(topic = VoucherOrderServiceImpl.VOUCHER_ORDER_TOPIC, consumerGroup = "group1")
public class VoucherOrderRocketMqConsumer implements RocketMQListener<VoucherOrder> {

    @Autowired
    private RedissonClient redissonClient;
    @Autowired
    private IVoucherOrderService voucherOrderService;

    @Override
    public void onMessage(VoucherOrder voucherOrder) {
        // 只有事务消息提交后才会进入这里，因此能到这里的订单已经完成 Redis 预扣。
        Long userId = voucherOrder.getUserId();
        // 按用户维度加锁，避免同一用户的重复消息并发落库。
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        boolean isLock = lock.tryLock();
        if (!isLock) {
            // 拿不到锁说明同一用户已有订单正在处理，直接结束本次重复消费。
            log.error("不允许重复下单");
            return;
        }
        try {
            // 订单落库和数据库库存扣减仍走 Service 事务方法，失败时交给 RocketMQ 重试。
            voucherOrderService.createVoucherOrder(voucherOrder);
        } finally {
            lock.unlock();
        }
    }
}

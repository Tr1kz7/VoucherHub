package com.hmdp.notification;

import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

/**
 * 站内信任务消费者。
 *
 * 使用独立的消费者组和消费线程处理站内信，秒杀订单继续由原有消费者处理。
 */
@Component
@RocketMQMessageListener(topic = OrderNotificationService.TOPIC,
        consumerGroup = "hmdp-notification-inbox-consumer", consumeThreadNumber = 2)
public class InboxConsumer implements RocketMQListener<String> {
    private final OrderNotificationService notifications;

    public InboxConsumer(OrderNotificationService notifications) {
        this.notifications = notifications;
    }

    /**
     * 根据消息中的任务 ID 写入送达状态。数据库更新出错时让异常交给 RocketMQ 处理重试。
     */
    @Override
    public void onMessage(String id) {
        notifications.deliverInbox(Long.parseLong(id));
    }
}

package com.hmdp.notification;

import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 站内信任务发布器。
 *
 * 定时扫描数据库里已提交的任务，通过 RocketMQ 发送任务 ID。任务在送达前一直可以被重试。
 */
@Slf4j
@Component
public class InboxPublisher {
    private final OrderNotificationService notifications;
    private final RocketMQTemplate rocketMQ;

    public InboxPublisher(OrderNotificationService notifications, RocketMQTemplate rocketMQ) {
        this.notifications = notifications;
        this.rocketMQ = rocketMQ;
    }

    /**
     * 每轮结束后等待 5 秒，再扫描一批到达重试时间的任务。
     */
    @Scheduled(fixedDelay = 5000, initialDelay = 5000)
    public void publishPending() {
        for (long id : notifications.dueTasks()) {
            if (notifications.claim(id)) {
                publish(id);
            }
        }
    }

    /**
     * 同步发送单条任务 ID，根据 Broker 返回结果记录本轮投递情况。
     */
    private void publish(long id) {
        try {
            SendStatus status = rocketMQ.syncSend(OrderNotificationService.TOPIC, String.valueOf(id), 2000)
                    .getSendStatus();
            if (status == SendStatus.SEND_OK) {
                notifications.recordPublished(id);
            } else {
                notifications.recordPublishFailure(id, status.name());
            }
        } catch (RuntimeException error) {
            notifications.recordPublishFailure(id, error.getClass().getSimpleName());
            log.warn("站内信任务投递失败，下一轮将重试，id={}", id, error);
        }
    }
}

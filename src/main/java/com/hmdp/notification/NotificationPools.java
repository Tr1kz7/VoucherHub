package com.hmdp.notification;

import org.springframework.stereotype.Component;
import javax.annotation.PreDestroy;
import java.util.EnumMap;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 验证码、订单短信和批量上新邮件互不占用工作线程。站内信继续使用独立 MQ 消费组。 */
@Component
class NotificationPools {
    private final EnumMap<NotificationTemplate, ThreadPoolExecutor> pools = new EnumMap<>(NotificationTemplate.class);

    NotificationPools() {
        for (NotificationTemplate template : NotificationTemplate.values()) {
            if (template.channel == NotificationTemplate.Channel.INBOX) continue;
            AtomicInteger sequence = new AtomicInteger();
            int size = template == NotificationTemplate.LOGIN_SMS ? 4 : 2;
            pools.put(template, new ThreadPoolExecutor(size, size, 0, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(32), task ->
                    new Thread(task, "notify-" + template + "-" + sequence.incrementAndGet())));
        }
    }

    ThreadPoolExecutor get(NotificationTemplate template) {
        return pools.get(template);
    }

    @PreDestroy
    void stop() {
        pools.values().forEach(ThreadPoolExecutor::shutdownNow);
    }
}

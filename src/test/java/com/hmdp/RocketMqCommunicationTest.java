package com.hmdp;

import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = RocketMqCommunicationTest.RocketMqTestApplication.class)
class RocketMqCommunicationTest {

    private static final String ROCKETMQ_TEST_TOPIC = "hmdp-test-topic";
    private static final AtomicReference<String> EXPECTED_ROCKETMQ_MESSAGE = new AtomicReference<>();
    private static final AtomicReference<String> RECEIVED_ROCKETMQ_MESSAGE = new AtomicReference<>();
    private static volatile CountDownLatch rocketMqLatch = new CountDownLatch(1);

    @Autowired
    private RocketMQTemplate rocketMQTemplate;

    @Test
    void testRocketMqSendAndConsume() throws InterruptedException {
        String message = "rocketmq-test-" + UUID.randomUUID();
        EXPECTED_ROCKETMQ_MESSAGE.set(message);
        RECEIVED_ROCKETMQ_MESSAGE.set(null);
        rocketMqLatch = new CountDownLatch(1);

        rocketMQTemplate.convertAndSend(ROCKETMQ_TEST_TOPIC, message);

        assertTrue(rocketMqLatch.await(10, TimeUnit.SECONDS), "RocketMQ 消息没有在限定时间内被消费");
        assertEquals(message, RECEIVED_ROCKETMQ_MESSAGE.get());
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(RocketMqTestConsumer.class)
    static class RocketMqTestApplication {
    }

    @Component
    @RocketMQMessageListener(topic = ROCKETMQ_TEST_TOPIC, consumerGroup = "group1")
    public static class RocketMqTestConsumer implements RocketMQListener<String> {
        @Override
        public void onMessage(String message) {
            if (message.equals(EXPECTED_ROCKETMQ_MESSAGE.get())) {
                RECEIVED_ROCKETMQ_MESSAGE.set(message);
                rocketMqLatch.countDown();
            }
        }
    }
}

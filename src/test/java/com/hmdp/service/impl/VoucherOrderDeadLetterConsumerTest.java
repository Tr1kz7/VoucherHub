package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VoucherOrderDeadLetterConsumerTest {

    @Test
    void deadLetterConsumerListensToMainConsumerDeadLetterTopic() {
        RocketMQMessageListener listener = VoucherOrderDeadLetterConsumer.class
                .getAnnotation(RocketMQMessageListener.class);

        assertEquals("%DLQ%group1", listener.topic());
        assertEquals("group1-dlq", listener.consumerGroup());
    }

    @Test
    void deadLetterMessageTriggersRollbackOnlyCompensation() throws Exception {
        RecordingCompensationService compensationService = new RecordingCompensationService();
        VoucherOrderDeadLetterConsumer consumer = new VoucherOrderDeadLetterConsumer();
        setField(consumer, "voucherOrderCompensationService", compensationService);
        VoucherOrder voucherOrder = new VoucherOrder();

        consumer.onMessage(voucherOrder);

        assertEquals(voucherOrder, compensationService.voucherOrder);
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static class RecordingCompensationService extends VoucherOrderCompensationService {
        private VoucherOrder voucherOrder;

        @Override
        public boolean rollbackDeadLetterOrder(VoucherOrder voucherOrder) {
            this.voucherOrder = voucherOrder;
            return true;
        }
    }
}

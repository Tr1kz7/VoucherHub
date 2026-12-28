package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.Message;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class VoucherOrderRocketMqTest {

    @Test
    void sendVoucherOrderInTransactionUsesSharedTopicAndOrderPayload() throws Exception {
        RocketMQTemplate rocketMQTemplate = mock(RocketMQTemplate.class);
        VoucherOrderServiceImpl service = new VoucherOrderServiceImpl();
        setField(service, "rocketMQTemplate", rocketMQTemplate);

        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(1L);
        voucherOrder.setUserId(2L);
        voucherOrder.setVoucherId(3L);

        VoucherOrderServiceImpl.Attempt attempt = new VoucherOrderServiceImpl.Attempt(voucherOrder, false);
        service.sendVoucherOrderInTransaction(attempt);

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(rocketMQTemplate).sendMessageInTransaction(
                eq(VoucherOrderServiceImpl.VOUCHER_ORDER_TOPIC),
                messageCaptor.capture(),
                eq(attempt)
        );
        assertSame(voucherOrder, messageCaptor.getValue().getPayload());
        assertEquals(voucherOrder.getId(), messageCaptor.getValue().getHeaders().get(VoucherOrderServiceImpl.ORDER_ID_HEADER));
        assertEquals(voucherOrder.getUserId(), messageCaptor.getValue().getHeaders().get(VoucherOrderServiceImpl.USER_ID_HEADER));
        assertEquals(voucherOrder.getVoucherId(), messageCaptor.getValue().getHeaders().get(VoucherOrderServiceImpl.VOUCHER_ID_HEADER));
    }

    @Test
    void consumerListensToTheSameTopicAsProducer() {
        RocketMQMessageListener listener = VoucherOrderRocketMqConsumer.class
                .getAnnotation(RocketMQMessageListener.class);

        assertEquals(VoucherOrderServiceImpl.VOUCHER_ORDER_TOPIC, listener.topic());
        assertEquals("group1", listener.consumerGroup());
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

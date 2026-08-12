package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VoucherOrderTransactionListenerTest {

    @Test
    void executeLocalTransactionCommitsAfterLuaSuccess() throws Exception {
        VoucherOrderServiceImpl voucherOrderService = mock(VoucherOrderServiceImpl.class);
        VoucherOrderTransactionListener listener = new VoucherOrderTransactionListener();
        setField(listener, "voucherOrderService", voucherOrderService);
        VoucherOrder voucherOrder = voucherOrder();
        when(voucherOrderService.executeSeckillScript(voucherOrder)).thenReturn(0L);

        RocketMQLocalTransactionState state = listener.executeLocalTransaction(
                MessageBuilder.withPayload(voucherOrder).build(),
                voucherOrder
        );

        assertEquals(RocketMQLocalTransactionState.COMMIT, state);
    }

    @Test
    void checkLocalTransactionOnlyReadsReservedOrderFlag() throws Exception {
        VoucherOrderServiceImpl voucherOrderService = mock(VoucherOrderServiceImpl.class);
        VoucherOrderTransactionListener listener = new VoucherOrderTransactionListener();
        setField(listener, "voucherOrderService", voucherOrderService);
        VoucherOrder voucherOrder = voucherOrder();
        Message<VoucherOrder> message = MessageBuilder.withPayload(voucherOrder).build();
        when(voucherOrderService.hasReservedOrderInRedis(voucherOrder)).thenReturn(true);

        RocketMQLocalTransactionState state = listener.checkLocalTransaction(message);

        assertEquals(RocketMQLocalTransactionState.COMMIT, state);
        verify(voucherOrderService, never()).executeSeckillScript(voucherOrder);
    }

    @Test
    void checkLocalTransactionCanResolveOrderFromHeaders() throws Exception {
        VoucherOrderServiceImpl voucherOrderService = mock(VoucherOrderServiceImpl.class);
        VoucherOrderTransactionListener listener = new VoucherOrderTransactionListener();
        setField(listener, "voucherOrderService", voucherOrderService);
        VoucherOrder voucherOrder = voucherOrder();
        Message<byte[]> message = MessageBuilder.withPayload(new byte[0])
                .setHeader(VoucherOrderServiceImpl.ORDER_ID_HEADER, voucherOrder.getId())
                .setHeader(VoucherOrderServiceImpl.USER_ID_HEADER, voucherOrder.getUserId())
                .setHeader(VoucherOrderServiceImpl.VOUCHER_ID_HEADER, voucherOrder.getVoucherId())
                .build();
        when(voucherOrderService.hasReservedOrderInRedis(voucherOrder)).thenReturn(true);

        RocketMQLocalTransactionState state = listener.checkLocalTransaction(message);

        assertEquals(RocketMQLocalTransactionState.COMMIT, state);
    }

    private VoucherOrder voucherOrder() {
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(1L);
        voucherOrder.setUserId(2L);
        voucherOrder.setVoucherId(3L);
        return voucherOrder;
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

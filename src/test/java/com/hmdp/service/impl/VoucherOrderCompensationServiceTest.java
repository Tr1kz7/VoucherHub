package com.hmdp.service.impl;

import com.hmdp.constant.RedisConstants;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class VoucherOrderCompensationServiceTest {

    @Test
    void buildAndParseReservedOrderMemberUseSameOrderFields() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        VoucherOrder voucherOrder = voucherOrder();

        String member = service.buildReservedOrderMember(voucherOrder);
        VoucherOrder parsed = service.parseReservedOrder(member);

        assertEquals("1:2:3", member);
        assertEquals(voucherOrder.getId(), parsed.getId());
        assertEquals(voucherOrder.getUserId(), parsed.getUserId());
        assertEquals(voucherOrder.getVoucherId(), parsed.getVoucherId());
    }

    @Test
    void clearReservedOrderRemovesRedisZSetMember() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ZSetOperations<String, String> zSetOperations = mock(ZSetOperations.class);
        org.mockito.Mockito.when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        VoucherOrderCompensationService service = new VoucherOrderCompensationService();
        service.setStringRedisTemplate(redisTemplate);
        service.setVoucherOrderService(mock(IVoucherOrderService.class));

        service.clearReservedOrder(voucherOrder());

        verify(zSetOperations).remove(eq(RedisConstants.SECKILL_RESERVED_ORDERS_KEY), eq("1:2:3"));
    }

    @Test
    void retryCreateThenClearWhenOrderCanBeMadeUp() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(false);
        service.existsResults.add(true);

        boolean success = service.makeUpOrRollbackReservedOrder(voucherOrder());

        assertTrue(success);
        assertEquals(1, service.createCount);
        assertEquals(1, service.clearCount);
        assertEquals(0, service.rollbackCount);
    }

    @Test
    void rollbackWhenMakeUpStillHasNoDbOrder() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(false);
        service.existsResults.add(false);
        service.reservedOrderExists = true;

        boolean success = service.makeUpOrRollbackReservedOrder(voucherOrder());

        assertFalse(success);
        assertEquals(1, service.createCount);
        assertEquals(0, service.clearCount);
        assertEquals(1, service.rollbackCount);
    }

    @Test
    void skipMakeUpWhenReservedOrderWasAlreadyRemoved() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(false);
        service.reservedOrderExists = false;

        boolean success = service.makeUpOrRollbackReservedOrder(voucherOrder());

        assertFalse(success);
        assertEquals(0, service.createCount);
        assertEquals(0, service.clearCount);
        assertEquals(0, service.rollbackCount);
    }

    @Test
    void rollbackOnlyForDeadLetterWhenDbOrderMissing() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(false);

        boolean success = service.rollbackDeadLetterOrder(voucherOrder());

        assertFalse(success);
        assertEquals(0, service.createCount);
        assertEquals(0, service.clearCount);
        assertEquals(1, service.rollbackCount);
    }

    private VoucherOrder voucherOrder() {
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(1L);
        voucherOrder.setUserId(2L);
        voucherOrder.setVoucherId(3L);
        return voucherOrder;
    }

    private static class TestableVoucherOrderCompensationService extends VoucherOrderCompensationService {
        private final List<Boolean> existsResults = new ArrayList<>();
        private int createCount;
        private int clearCount;
        private int rollbackCount;
        private boolean reservedOrderExists = true;

        TestableVoucherOrderCompensationService() {
            this(mock(StringRedisTemplate.class));
        }

        TestableVoucherOrderCompensationService(StringRedisTemplate redisTemplate) {
            setStringRedisTemplate(redisTemplate);
            setVoucherOrderService(mock(IVoucherOrderService.class));
        }

        @Override
        protected boolean existsVoucherOrder(VoucherOrder voucherOrder) {
            return existsResults.remove(0);
        }

        @Override
        protected void createVoucherOrder(VoucherOrder voucherOrder) {
            createCount++;
        }

        @Override
        public boolean hasReservedOrder(VoucherOrder voucherOrder) {
            return reservedOrderExists;
        }

        @Override
        protected boolean executeWithUserLock(VoucherOrder voucherOrder, Supplier<Boolean> action) {
            return action.get();
        }

        @Override
        public void clearReservedOrder(VoucherOrder voucherOrder) {
            clearCount++;
        }

        @Override
        public void rollbackReservedOrder(VoucherOrder voucherOrder) {
            rollbackCount++;
        }
    }
}

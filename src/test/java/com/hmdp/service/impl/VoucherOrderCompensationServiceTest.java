package com.hmdp.service.impl;

import com.hmdp.constant.RedisConstants;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.OrderCreateResult;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VoucherOrderCompensationServiceTest {

    @Test
    void consumerScannerAndDeadLetterUseSameLockForSameUserAndVoucher() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(true);
        service.existsResults.add(true);
        service.existsResults.add(true);
        service.existsResults.add(true);
        VoucherOrder order = voucherOrder();
        VoucherOrder anotherOrderForSameVoucher = voucherOrder();
        anotherOrderForSameVoucher.setId(4L);
        VoucherOrder anotherVoucher = voucherOrder();
        anotherVoucher.setVoucherId(5L);

        service.confirmConsumedOrder(order);
        service.makeUpOrRollbackReservedOrder(anotherOrderForSameVoucher);
        service.rollbackDeadLetterOrder(order);
        service.confirmConsumedOrder(anotherVoucher);

        verify(service.mockRedissonClient, times(3)).getLock("lock:order:2:3");
        verify(service.mockRedissonClient).getLock("lock:order:2:5");
    }

    @Test
    void consumerClearsReservationAfterDatabaseConfirmation() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(false);
        VoucherOrder order = voucherOrder();

        assertTrue(service.confirmConsumedOrder(order));

        assertEquals(1, service.createCount);
        assertEquals(1, service.clearCount);
    }

    @Test
    void scannerClearsReservationWithoutRecreatingExistingOrder() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(true);
        VoucherOrder order = voucherOrder();

        assertTrue(service.makeUpOrRollbackReservedOrder(order));

        assertEquals(0, service.createCount);
        assertEquals(1, service.clearCount);
    }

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
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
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

        boolean success = service.makeUpOrRollbackReservedOrder(voucherOrder());

        assertTrue(success);
        assertEquals(1, service.createCount);
        assertEquals(1, service.clearCount);
        assertEquals(0, service.rollbackCount);
    }

    @Test
    void consumerAndScannerStopOnSoldOutWithoutReturningPhantomStock() {
        for (boolean scanner : new boolean[]{true, false}) {
            TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
            service.existsResults.add(false);
            service.result = OrderCreateResult.OUT_OF_STOCK;
            assertFalse(scanner ? service.makeUpOrRollbackReservedOrder(voucherOrder())
                    : service.confirmConsumedOrder(voucherOrder()));
            assertEquals("SOLD_OUT", service.reason);
            assertEquals(0, service.rollbackCount);
            assertEquals(0, service.clearCount);
        }
    }

    @Test
    void unknownTransactionOutcomeKeepsReservationForRetry() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(false);
        service.failure = new IllegalStateException("commit unknown");
        assertThrows(IllegalStateException.class, () -> service.makeUpOrRollbackReservedOrder(voucherOrder()));
        assertEquals(0, service.clearCount);
        assertEquals(0, service.rollbackCount);
        assertEquals(null, service.reason);
    }

    @Test
    void lateDeadLetterCannotReopenTerminatedReservation() {
        TestableVoucherOrderCompensationService service = new TestableVoucherOrderCompensationService();
        service.existsResults.add(false);
        service.reservedOrderExists = false;
        assertFalse(service.rollbackDeadLetterOrder(voucherOrder()));
        assertEquals(0, service.rollbackCount);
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
        private final RedissonClient mockRedissonClient = mock(RedissonClient.class);
        private final List<Boolean> existsResults = new ArrayList<>();
        private int createCount;
        private int clearCount;
        private int rollbackCount;
        private boolean reservedOrderExists = true;

        TestableVoucherOrderCompensationService() {
            this(mock(StringRedisTemplate.class));
        }

        TestableVoucherOrderCompensationService(StringRedisTemplate redisTemplate) {
            RLock lock = mock(RLock.class);
            when(lock.tryLock()).thenReturn(true);
            when(mockRedissonClient.getLock(anyString())).thenReturn(lock);
            ReflectionTestUtils.setField(this, "redissonClient", mockRedissonClient);
            setStringRedisTemplate(redisTemplate);
            setVoucherOrderService(mock(IVoucherOrderService.class));
        }

        @Override
        protected boolean existsVoucherOrder(VoucherOrder voucherOrder) {
            return existsResults.remove(0);
        }

        private OrderCreateResult result = OrderCreateResult.SUCCESS;
        private RuntimeException failure;
        private String reason;

        @Override
        protected void terminate(VoucherOrder order, String reason) {
            this.reason = reason;
        }

        @Override
        protected OrderCreateResult createVoucherOrder(VoucherOrder voucherOrder) {
            createCount++;
            if (failure != null) throw failure;
            return result;
        }

        @Override
        public boolean hasReservedOrder(VoucherOrder voucherOrder) {
            return reservedOrderExists;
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

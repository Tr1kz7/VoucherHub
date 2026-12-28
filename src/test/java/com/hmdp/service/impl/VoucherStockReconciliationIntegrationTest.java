package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.SeckillVoucherMapper;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.notification.OrderNotificationService;
import com.hmdp.service.OrderCreateResult;
import com.hmdp.utils.UserHolder;
import com.hmdp.utils.RedisIdWorker;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.apache.ibatis.mapping.Environment;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;

import static com.hmdp.constant.RedisConstants.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 使用连接级 MySQL 临时表、Redis 15 号库随机券。仅替换 MQ 传输与分布式锁。 */
@EnabledIfEnvironmentVariable(named = "RUN_VOUCHER_RETURN_IT", matches = "true")
class VoucherStockReconciliationIntegrationTest {
    private final long vid = ThreadLocalRandom.current().nextLong(10000000000L, 90000000000L);
    private final String stock = SECKILL_STOCK_KEY + vid;
    private final VoucherOrderServiceImpl orders = new VoucherOrderServiceImpl();
    private final List<Long> sent = new ArrayList<>();
    private final List<VoucherOrder> requests = new ArrayList<>();
    private SingleConnectionDataSource ds;
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;
    private VoucherOrderCompensationService compensation;
    private VoucherStockReconciliationService recovery;
    private boolean brokerDown;

    @BeforeEach
    void setup() {
        ds = new SingleConnectionDataSource(System.getenv("MYSQL_URL"),
                System.getenv("MYSQL_USERNAME"), System.getenv("MYSQL_PASSWORD"), true);
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        db.execute("CREATE TEMPORARY TABLE tb_voucher (id BIGINT PRIMARY KEY, type INT, status INT, valid_until DATETIME)");
        db.execute("CREATE TEMPORARY TABLE tb_seckill_voucher (voucher_id BIGINT PRIMARY KEY, stock INT, "
                + "begin_time DATETIME, end_time DATETIME, create_time DATETIME, update_time DATETIME)");
        db.execute("CREATE TEMPORARY TABLE tb_voucher_order (id BIGINT PRIMARY KEY, user_id BIGINT, voucher_id BIGINT, "
                + "status INT, return_pending INT DEFAULT 0, claim_slot INT GENERATED ALWAYS AS (IF(status=3,NULL,1)))");
        db.execute("CREATE TEMPORARY TABLE tb_order_notification (order_id BIGINT, user_id BIGINT, voucher_id BIGINT, "
                + "channel VARCHAR(20), title VARCHAR(50), content TEXT)");
        db.execute("CREATE TEMPORARY TABLE tb_notification_task (template VARCHAR(48), business_id BIGINT, user_id BIGINT)");
        db.update("INSERT INTO tb_voucher VALUES (?,1,1,NULL)", vid);
        db.update("INSERT INTO tb_seckill_voucher VALUES (?,0,NOW()-INTERVAL 1 DAY,NOW()+INTERVAL 1 DAY,NULL,NULL)", vid);
        MybatisConfiguration cfg = new MybatisConfiguration(new Environment("test", new SpringManagedTransactionFactory(), ds));
        cfg.addMapper(VoucherOrderMapper.class);
        cfg.addMapper(SeckillVoucherMapper.class);
        SqlSessionTemplate session = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(cfg));
        VoucherOrderMapper mapper = session.getMapper(VoucherOrderMapper.class);
        SeckillVoucherServiceImpl flash = new SeckillVoucherServiceImpl();
        ReflectionTestUtils.setField(flash, "baseMapper", session.getMapper(SeckillVoucherMapper.class));
        ReflectionTestUtils.setField(orders, "baseMapper", mapper);
        ReflectionTestUtils.setField(orders, "seckillVoucherService", flash);
        ReflectionTestUtils.setField(orders, "orderNotifications", new OrderNotificationService(db));
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration("127.0.0.1", 6379);
        config.setDatabase(15);
        config.setPassword(System.getenv("REDIS_PASSWORD"));
        factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        ReflectionTestUtils.setField(orders, "stringRedisTemplate", redis);
        RLock lock = mock(RLock.class);
        RedissonClient locks = mock(RedissonClient.class);
        when(lock.tryLock()).thenReturn(true);
        when(locks.getLock(anyString())).thenReturn(lock);
        compensation = new VoucherOrderCompensationService() {
            @Override
            protected OrderCreateResult createVoucherOrder(VoucherOrder order) {
                return tx.execute(t -> orders.createVoucherOrder(order));
            }
        };
        compensation.setStringRedisTemplate(redis);
        compensation.setVoucherOrderService(orders);
        ReflectionTestUtils.setField(compensation, "redissonClient", locks);
        VoucherOrderTransactionListener listener = new VoucherOrderTransactionListener();
        ReflectionTestUtils.setField(listener, "voucherOrderService", orders);
        RocketMQTemplate mq = mock(RocketMQTemplate.class);
        doAnswer(call -> {
            if (brokerDown) throw new IllegalStateException("broker unavailable");
            VoucherOrderServiceImpl.Attempt attempt = call.getArgument(2);
            sent.add(attempt.order.getId());
            RocketMQLocalTransactionState state = listener.executeLocalTransaction(call.getArgument(1), attempt);
            TransactionSendResult result = new TransactionSendResult();
            result.setLocalTransactionState(state == RocketMQLocalTransactionState.COMMIT
                    ? LocalTransactionState.COMMIT_MESSAGE : LocalTransactionState.ROLLBACK_MESSAGE);
            return result;
        }).when(mq).sendMessageInTransaction(anyString(), any(), any());
        ReflectionTestUtils.setField(orders, "rocketMQTemplate", mq);
        recovery = new VoucherStockReconciliationService(redis, db, tx, orders, mapper, locks);
    }

    private VoucherOrder request(long user, long seq) {
        VoucherOrder order = new VoucherOrder().setUserId(user).setId(vid * 1000000 + seq).setVoucherId(vid);
        requests.add(order);
        return order;
    }

    @Test
    void phantomStockIsNotRecycledEvenAfterScannerAndDeadLetter() {
        redis.opsForValue().set(stock, "2");
        VoucherOrder first = request(42, 1);
        assertEquals("RESERVED", orders.admission(first, "RESERVE"));
        assertFalse(compensation.confirmConsumedOrder(first));
        assertEquals("1", redis.opsForValue().get(stock));
        assertFalse(compensation.makeUpOrRollbackReservedOrder(first));
        assertFalse(compensation.rollbackDeadLetterOrder(first));
        assertFalse(orders.hasReservedOrderInRedis(first));
        VoucherOrder next = request(43, 2);
        assertEquals("TICKET:" + next.getId(), orders.admission(next, "RESERVE"));
        assertFalse(compensation.hasReservedOrder(next));
        recovery.recoverVoucher(vid);
        assertEquals("0", redis.opsForValue().get(stock));
        assertEquals("SOLD_OUT", orders.admission(request(44, 3), "RESERVE"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM tb_order_notification", Integer.class));
        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        assertEquals("SOLD_OUT", orders.seckillResult(first.getId()).getData());
        assertEquals("PENDING", orders.seckillResult(next.getId()).getData());
        user.setId(43L);
        assertEquals("SOLD_OUT", orders.seckillResult(next.getId()).getData());
    }

    @Test
    void waitsForInFlightThenDrainsInOrderEvenAfterBrokerFailureAndRetries() {
        db.update("UPDATE tb_seckill_voucher SET stock=2");
        redis.opsForValue().set(stock, "2");
        VoucherOrder inFlight = request(41, 1);
        assertEquals("RESERVED", orders.admission(inFlight, "RESERVE"));
        redis.opsForHash().put(SECKILL_RECOVERY, String.valueOf(vid), "RECONCILING");
        VoucherOrder first = request(42, 2);
        VoucherOrder second = request(43, 3);
        assertEquals("TICKET:" + first.getId(), orders.admission(first, "CHECK"));
        assertEquals("TICKET:" + first.getId(), orders.admission(request(42, 4), "CHECK"));
        assertEquals("TICKET:" + second.getId(), orders.admission(second, "RESERVE"));
        recovery.recoverVoucher(vid);
        assertTrue(sent.isEmpty());
        assertTrue(compensation.confirmConsumedOrder(inFlight));
        brokerDown = true;
        assertThrows(IllegalStateException.class, () -> recovery.recoverVoucher(vid));
        VoucherOrder late = request(44, 5);
        assertEquals("TICKET:" + late.getId(), orders.admission(late, "CHECK"));
        assertEquals("RETRY", orders.admission(second, "DRAIN"));
        brokerDown = false;
        recovery.recoverVoucher(vid);
        assertEquals(Arrays.asList(first.getId()), sent);
        assertEquals("SOLD_OUT", redis.opsForValue().get(SECKILL_FAILURE + "43:" + second.getId()));
        assertEquals("SOLD_OUT", redis.opsForValue().get(SECKILL_FAILURE + "44:" + late.getId()));
        assertEquals("0", redis.opsForValue().get(stock));
        assertTrue(compensation.hasReservedOrder(first));
        assertFalse(compensation.hasReservedOrder(second));
        assertEquals("TICKET:" + first.getId(), orders.admission(request(42, 6), "CHECK"));
        assertTrue(compensation.confirmConsumedOrder(first));
        assertFalse(redis.opsForHash().hasKey(SECKILL_RECOVERY, String.valueOf(vid)));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM tb_voucher_order", Integer.class));
        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        assertEquals("CLAIMED", orders.seckillResult(first.getId()).getData());
    }

    @Test
    void auditRestoresLowStockAndAbsorbsPendingReturnExactlyOnce() {
        db.update("UPDATE tb_seckill_voucher SET stock=4");
        db.update("INSERT INTO tb_voucher_order(id,user_id,voucher_id,status,return_pending) VALUES "
                + "(101,42,?,3,1),(102,43,?,1,0)", vid, vid);
        redis.opsForValue().set(stock, "0");
        redis.opsForSet().add(SECKILL_ORDER_KEY + vid, "42");
        recovery.audit();
        recovery.recoverVoucher(vid);
        assertEquals("4", redis.opsForValue().get(stock));
        assertEquals(0, db.queryForObject("SELECT return_pending FROM tb_voucher_order WHERE id=101", Integer.class));
        assertFalse(redis.opsForSet().isMember(SECKILL_ORDER_KEY + vid, "42"));
        assertEquals("102", redis.opsForHash().get(SECKILL_OWNER_KEY + vid, "43"));
        assertEquals("DUPLICATE", orders.admission(request(43, 1), "RESERVE"));
    }

    @Test
    void missingKeyDoesNotCreateStockAndClosedActivityDoesNotDrainIntoMq() {
        VoucherOrder lost = request(42, 1);
        redis.opsForValue().set(stock, "1");
        assertEquals("RESERVED", orders.admission(lost, "RESERVE"));
        redis.delete(stock);
        assertFalse(compensation.rollbackDeadLetterOrder(lost));
        assertNull(redis.opsForValue().get(stock));
        VoucherOrder queued = request(43, 2);
        assertEquals("TICKET:" + queued.getId(), orders.admission(queued, "CHECK"));
        db.update("UPDATE tb_seckill_voucher SET end_time=NOW()");
        recovery.recoverVoucher(vid);
        assertTrue(sent.isEmpty());
        assertEquals("CLOSED", redis.opsForValue().get(SECKILL_FAILURE + "43:" + queued.getId()));
        assertEquals("0", redis.opsForValue().get(stock));
    }

    @Test
    void concurrentRequestsReuseOneTicketAndOnlyOnePreDeduction() throws Exception {
        db.update("UPDATE tb_seckill_voucher SET stock=3");
        redis.opsForValue().set(stock, "bad value");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> answers = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                VoucherOrder order = request(42, i);
                answers.add(pool.submit(() -> {
                    start.await();
                    return orders.admission(order, "CHECK");
                }));
            }
            start.countDown();
            String ticket = answers.get(0).get(5, TimeUnit.SECONDS);
            assertTrue(ticket.startsWith("TICKET:"));
            for (Future<String> answer : answers) assertEquals(ticket, answer.get(5, TimeUnit.SECONDS));
            recovery.recoverVoucher(vid);
            assertEquals(Arrays.asList(Long.valueOf(ticket.substring(7))), sent);
            assertEquals("2", redis.opsForValue().get(stock));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void missingDatabaseStockClosesQueueAndNeverInventsStock() {
        db.update("DELETE FROM tb_seckill_voucher WHERE voucher_id=?", vid);
        VoucherOrder order = request(41, 1);
        redis.opsForValue().set(stock, "5");
        assertEquals("RESERVED", orders.admission(order, "RESERVE"));
        assertFalse(compensation.makeUpOrRollbackReservedOrder(order));
        assertEquals("CLOSED", redis.opsForValue().get(SECKILL_FAILURE + "41:" + order.getId()));
        recovery.recoverVoucher(vid);
        assertEquals("0", redis.opsForValue().get(stock));
    }

    @Test
    void duplicateClaimRepairsOriginalOwnerInsteadOfLosingTheirClaim() {
        db.update("UPDATE tb_seckill_voucher SET stock=2");
        db.update("INSERT INTO tb_voucher_order(id,user_id,voucher_id,status) VALUES (103,42,?,1)", vid);
        redis.opsForValue().set(stock, "2");
        VoucherOrder duplicate = request(42, 1);
        assertEquals("RESERVED", orders.admission(duplicate, "RESERVE"));
        assertFalse(compensation.confirmConsumedOrder(duplicate));
        recovery.recoverVoucher(vid);
        assertEquals("103", redis.opsForHash().get(SECKILL_OWNER_KEY + vid, "42"));
        assertEquals("2", redis.opsForValue().get(stock));
        assertEquals("DUPLICATE", orders.admission(request(42, 2), "CHECK"));
    }

    @Test
    void requestKeepsOriginalIdFromQueueThroughReservationAndCommit() {
        db.update("UPDATE tb_seckill_voucher SET stock=1");
        VoucherOrder first = request(42, 1);
        VoucherOrder retry = request(42, 2);
        RedisIdWorker ids = mock(RedisIdWorker.class);
        when(ids.nextId("order:")).thenReturn(first.getId(), retry.getId());
        ReflectionTestUtils.setField(orders, "redisIdWorker", ids);
        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        // 库存键缺失，首次请求和重复点击都应得到同一张凭证。
        assertEquals(first.getId(), orders.seckillVoucher(vid).getData());
        assertEquals(first.getId(), orders.seckillVoucher(vid).getData());
        assertTrue(sent.isEmpty());
        recovery.recoverVoucher(vid);
        assertEquals(Arrays.asList(first.getId()), sent);
        assertEquals("PENDING", orders.seckillResult(first.getId()).getData());
        assertTrue(compensation.confirmConsumedOrder(first));
        assertEquals("CLAIMED", orders.seckillResult(first.getId()).getData());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM tb_order_notification", Integer.class));
    }

    @Test
    void largeSnapshotKeepsEveryOwnerWithoutExpiringLiveKeys() {
        db.update("INSERT INTO tb_voucher_order(id,user_id,voucher_id,status) "
                + "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<513) "
                + "SELECT i+1000,i,?,1 FROM n", vid);
        recovery.audit();
        recovery.recoverVoucher(vid);
        assertEquals(513L, redis.opsForSet().size(SECKILL_ORDER_KEY + vid));
        assertEquals("1513", redis.opsForHash().get(SECKILL_OWNER_KEY + vid, "513"));
        assertEquals(-1L, redis.getExpire(SECKILL_OWNER_KEY + vid));
        assertEquals(-1L, redis.getExpire(SECKILL_ORDER_KEY + vid));
    }

    @AfterEach
    void cleanup() {
        UserHolder.removeUser();
        if (ds != null) ds.destroy();
        if (redis != null) {
            for (VoucherOrder order : requests) {
                redis.delete(SECKILL_FAILURE + order.getUserId() + ":" + order.getId());
                redis.opsForZSet().remove(SECKILL_RESERVED_ORDERS_KEY, compensation.buildReservedOrderMember(order));
            }
            redis.opsForHash().delete(SECKILL_RECOVERY, String.valueOf(vid));
            redis.delete(Arrays.asList(stock, SECKILL_OWNER_KEY + vid, SECKILL_ORDER_KEY + vid,
                    "seckill:waiting:" + vid, "seckill:tickets:" + vid));
        }
        if (factory != null) factory.destroy();
    }
}

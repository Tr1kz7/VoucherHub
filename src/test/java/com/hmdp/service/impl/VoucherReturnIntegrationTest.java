package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.hmdp.dto.UserDTO;
import com.hmdp.dto.VoucherOrderReceipt;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.exception.BusinessException;
import com.hmdp.mapper.SeckillVoucherMapper;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.notification.OrderNotificationService;
import com.hmdp.utils.UserHolder;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.*;

/** 本地集成测试只操作当前连接的临时表和 Redis 15 号库中的独立测试券。 */
@EnabledIfEnvironmentVariable(named = "RUN_VOUCHER_RETURN_IT", matches = "true")
class VoucherReturnIntegrationTest {
    @Test
    @SuppressWarnings("unchecked")
    void walletOrdersByDeadlineAndHidesHistoryOnlyAfter72Hours() {
        SingleConnectionDataSource ds = new SingleConnectionDataSource(System.getenv("MYSQL_URL"),
                System.getenv("MYSQL_USERNAME"), System.getenv("MYSQL_PASSWORD"), true);
        try {
            JdbcTemplate db = new JdbcTemplate(ds);
            db.execute("SET timestamp = 1800000000");
            db.execute("CREATE TEMPORARY TABLE tb_shop (id BIGINT PRIMARY KEY, name VARCHAR(20))");
            db.execute("CREATE TEMPORARY TABLE tb_voucher (id BIGINT PRIMARY KEY, valid_until DATETIME, "
                    + "type INT DEFAULT 0, title VARCHAR(20), rules TEXT, actual_value INT, shop_id BIGINT)");
            db.execute("CREATE TEMPORARY TABLE tb_voucher_order (id BIGINT PRIMARY KEY, user_id BIGINT DEFAULT 42, "
                    + "voucher_id BIGINT, status INT, create_time DATETIME DEFAULT CURRENT_TIMESTAMP, "
                    + "use_time DATETIME, return_time DATETIME)");
            db.update("INSERT INTO tb_voucher(id,valid_until) VALUES (1,NULL),(2,NOW()+INTERVAL 259200 SECOND),"
                    + "(3,NOW()+INTERVAL 259199 SECOND),(4,NOW()-INTERVAL 259200 SECOND),"
                    + "(5,NOW()-INTERVAL 259201 SECOND),(6,NOW()),(7,NOW()+INTERVAL 10 DAY)");
            db.update("UPDATE tb_voucher SET rules=? WHERE id=3", "仅限堂食\n无需预约");
            db.update("INSERT INTO tb_voucher_order(id,voucher_id,status) VALUES "
                    + "(1,3,1),(2,2,1),(3,7,1),(4,1,1),(5,4,4),(6,5,4),(7,6,1)");
            db.update("INSERT INTO tb_voucher_order(id,voucher_id,status,use_time,return_time) VALUES "
                    + "(8,1,2,NOW()-INTERVAL 259200 SECOND,NULL),(9,1,2,NOW()-INTERVAL 259201 SECOND,NULL),"
                    + "(10,1,3,NULL,NOW()-INTERVAL 259200 SECOND),(11,1,3,NULL,NOW()-INTERVAL 259201 SECOND)");
            UserDTO user = new UserDTO();
            user.setId(42L);
            UserHolder.saveUser(user);
            VoucherWalletService wallet = new VoucherWalletService(db);
            List<VoucherWalletService.WalletItem> active =
                    (List<VoucherWalletService.WalletItem>) wallet.list(1).getData();
            assertArrayEquals(new String[]{"1", "2", "3", "4"},
                    active.stream().map(VoucherWalletService.WalletItem::getOrderId).toArray());
            assertTrue(active.get(0).isExpiringSoon());
            assertEquals("仅限堂食\n无需预约", active.get(0).getRules());
            assertNull(active.get(1).getRules());
            assertFalse(active.get(1).isExpiringSoon());
            assertEquals(1L, active.get(1).getRefreshAfterSeconds());
            assertFalse(active.get(3).isExpiringSoon());
            assertNull(active.get(3).getRefreshAfterSeconds());
            assertEquals(1, ((List<?>) wallet.list(2).getData()).size());
            assertEquals(1, ((List<?>) wallet.list(3).getData()).size());
            assertEquals(2, ((List<?>) wallet.list(4).getData()).size());
            db.execute("SET timestamp = 1800000001");
            assertTrue(((List<?>) wallet.list(2).getData()).isEmpty());
            assertTrue(((List<?>) wallet.list(3).getData()).isEmpty());
            assertEquals(1, ((List<?>) wallet.list(4).getData()).size());
            assertEquals(11, db.queryForObject("SELECT COUNT(*) FROM tb_voucher_order", Integer.class));
        } finally {
            UserHolder.removeUser();
            ds.destroy();
        }
    }

    @Test
    void returnAndReclaim() {
        SingleConnectionDataSource ds = new SingleConnectionDataSource(System.getenv("MYSQL_URL"),
                System.getenv("MYSQL_USERNAME"), System.getenv("MYSQL_PASSWORD"), true);
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration("127.0.0.1", 6379);
        config.setDatabase(15);
        config.setPassword(System.getenv("REDIS_PASSWORD"));
        LettuceConnectionFactory factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        StringRedisTemplate redis = new StringRedisTemplate(factory);
        long vid = ThreadLocalRandom.current().nextLong(10000000000L, 90000000000L);
        String stock = "seckill:stock:" + vid;
        String owner = "seckill:owner:" + vid;
        String members = "seckill:order:" + vid;
        try {
            JdbcTemplate db = new JdbcTemplate(ds);
            db.execute("CREATE TEMPORARY TABLE tb_voucher_order (id BIGINT PRIMARY KEY, user_id BIGINT, voucher_id BIGINT, "
                    + "status INT, create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                    + "use_time DATETIME, return_time DATETIME, update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                    + "UNIQUE KEY uk_user_voucher(user_id,voucher_id)) ENGINE=InnoDB");
            db.execute("CREATE TEMPORARY TABLE tb_voucher (id BIGINT PRIMARY KEY, type INT, normal_stock INT, "
                    + "valid_until DATETIME, status INT DEFAULT 1, title VARCHAR(20), rules TEXT, actual_value INT, shop_id BIGINT DEFAULT 8)");
            db.execute("CREATE TEMPORARY TABLE tb_seckill_voucher (voucher_id BIGINT PRIMARY KEY, stock INT, "
                    + "begin_time DATETIME, end_time DATETIME)");
            db.execute("CREATE TEMPORARY TABLE tb_shop (id BIGINT PRIMARY KEY, name VARCHAR(20))");
            db.execute("ALTER TABLE tb_voucher_order ADD COLUMN claim_slot TINYINT GENERATED ALWAYS AS "
                    + "(IF(status = 3,NULL,1)) VIRTUAL, ADD COLUMN return_pending TINYINT DEFAULT 0, "
                    + "DROP INDEX uk_user_voucher, ADD UNIQUE INDEX uk_user_voucher(user_id,voucher_id,claim_slot)");
            db.update("INSERT INTO tb_voucher(id,type,normal_stock) VALUES (1,0,1),(2,0,NULL),(?,1,NULL)", vid);
            db.update("INSERT INTO tb_seckill_voucher VALUES (?,1,NOW()-INTERVAL 1 DAY,NOW()+INTERVAL 1 DAY)", vid);
            TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            VoucherWalletService wallet = new VoucherWalletService(db);
            VoucherReturnService returns = new VoucherReturnService(db, tx, redis);
            MybatisConfiguration cfg = new MybatisConfiguration(new Environment("test", new SpringManagedTransactionFactory(), ds));
            cfg.addMapper(VoucherMapper.class);
            cfg.addMapper(VoucherOrderMapper.class);
            cfg.addMapper(SeckillVoucherMapper.class);
            SqlSessionTemplate session = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(cfg));
            VoucherServiceImpl vouchers = new VoucherServiceImpl();
            SeckillVoucherServiceImpl flash = new SeckillVoucherServiceImpl();
            VoucherOrderServiceImpl orders = new VoucherOrderServiceImpl();
            ReflectionTestUtils.setField(vouchers, "baseMapper", session.getMapper(VoucherMapper.class));
            ReflectionTestUtils.setField(flash, "baseMapper", session.getMapper(SeckillVoucherMapper.class));
            ReflectionTestUtils.setField(orders, "baseMapper", session.getMapper(VoucherOrderMapper.class));
            ReflectionTestUtils.setField(orders, "voucherService", vouchers);
            ReflectionTestUtils.setField(orders, "seckillVoucherService", flash);
            db.execute("CREATE TEMPORARY TABLE tb_order_notification (order_id BIGINT, user_id BIGINT, "
                    + "voucher_id BIGINT, channel VARCHAR(20), title VARCHAR(50), content TEXT, "
                    + "UNIQUE KEY (order_id, channel)) ENGINE=InnoDB");
            db.execute("CREATE TEMPORARY TABLE tb_notification_task (template VARCHAR(48),business_id BIGINT,"
                    + "user_id BIGINT,UNIQUE KEY(template,business_id,user_id)) ENGINE=InnoDB");
            OrderNotificationService notifications = new OrderNotificationService(db);
            ReflectionTestUtils.setField(orders, "orderNotifications", notifications);
            ReflectionTestUtils.setField(orders, "stringRedisTemplate", redis);
            UserDTO user = new UserDTO();
            user.setId(42L);
            UserHolder.saveUser(user);
            for (long id : new long[]{1, 2}) {
                long first = claim(orders, tx, id);
                assertEquals(first, claim(orders, tx, id));
                assertEquals("你的普通券已领取，领取编号 " + first + "。",
                        db.queryForObject("SELECT content FROM tb_order_notification WHERE order_id=? "
                                + "AND user_id=42 AND voucher_id=? AND channel='INBOX' AND title='普通券领取成功'",
                                String.class, first, id));
                user.setId(43L);
                assertFalse(returns.returnVoucher(first).getSuccess());
                user.setId(42L);
                assertEquals(false, returns.returnVoucher(first).getData());
                assertTrue(returns.returnVoucher(first).getSuccess());
                assertEquals(id == 1 ? Integer.valueOf(1) : null,
                        db.queryForObject("SELECT normal_stock FROM tb_voucher WHERE id=?", Integer.class, id));
                long second = claim(orders, tx, id);
                assertNotEquals(first, second);
                returns.returnVoucher(first);
                assertEquals(second, claim(orders, tx, id));
                if (id == 1) {
                    assertFalse(wallet.redeem(9, second));
                    assertTrue(wallet.redeem(8, second));
                    assertFalse(wallet.redeem(8, second));
                } else {
                    db.update("UPDATE tb_voucher SET valid_until = NOW() WHERE id = ?", id);
                    assertFalse(wallet.redeem(8, second));
                    assertFalse(orders.orderNormalVoucher(id).getSuccess());
                    assertThrows(BusinessException.class, () -> returns.returnVoucher(second));
                    assertEquals(1, ((List<?>) wallet.list(4).getData()).size());
                    wallet.expire();
                    assertEquals(4, db.queryForObject("SELECT status FROM tb_voucher_order WHERE id=?", Integer.class, second));
                }
                assertThrows(BusinessException.class, () -> returns.returnVoucher(second));
            }
            assertEquals(4, db.queryForObject("SELECT COUNT(*) FROM tb_order_notification", Integer.class));
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM tb_notification_task", Integer.class));
            assertEquals(1, ((List<?>) wallet.list(2).getData()).size());
            assertEquals(2, ((List<?>) wallet.list(3).getData()).size());
            assertFalse(wallet.list(5).getSuccess());
            assertTrue(((List<?>) wallet.list(1).getData()).isEmpty());
            assertTrue(session.getMapper(VoucherOrderMapper.class).isSeckillOpen(vid));
            redis.opsForValue().set(stock, "1");
            for (long orderId : new long[]{101,102}) {
                VoucherOrder order = new VoucherOrder().setId(orderId).setVoucherId(vid).setUserId(42L);
                assertEquals("RESERVED", orders.admission(order, "RESERVE"));
                assertTrue(orders.hasReservedOrderInRedis(order));
                if (orderId == 102) {
                    VoucherOrder previous = new VoucherOrder().setId(101L).setVoucherId(vid).setUserId(42L);
                    assertFalse(orders.hasReservedOrderInRedis(previous));
                    VoucherOrderCompensationService compensation = new VoucherOrderCompensationService();
                    compensation.setStringRedisTemplate(redis);
                    redis.opsForZSet().add("seckill:reserved:orders", "101:42:" + vid, 1);
                    compensation.rollbackReservedOrder(previous);
                    assertFalse(compensation.hasReservedOrder(previous));
                    assertTrue(orders.hasReservedOrderInRedis(order));
                    assertTrue(redis.opsForSet().isMember(members, "42"));
                    assertEquals("0", redis.opsForValue().get(stock));
                }
                tx.executeWithoutResult(t -> orders.createVoucherOrder(order));
                notifications.recordSeckillOrderCreated(order);
                assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM tb_notification_task "
                        + "WHERE template='SECKILL_SMS' AND business_id=? AND user_id=42", Integer.class, orderId));
                assertEquals("秒杀券领取成功", db.queryForObject(
                        "SELECT title FROM tb_order_notification WHERE order_id=?", String.class, orderId));
                assertEquals(1, ((List<?>) wallet.list(1).getData()).size());
                if (orderId == 102) {
                    db.update("UPDATE tb_voucher_order SET return_pending=1 WHERE id=101");
                    returns.retryReturns();
                    assertEquals("102", redis.opsForHash().get(owner, "42"));
                    assertEquals("0", redis.opsForValue().get(stock));
                    redis.delete(stock);
                    assertEquals(true, returns.returnVoucher(orderId).getData());
                    redis.opsForValue().set(stock, "0");
                    returns.retryReturns();
                }
                assertEquals(false, returns.returnVoucher(orderId).getData());
                assertTrue(returns.returnVoucher(orderId).getSuccess());
                assertEquals("1", redis.opsForValue().get(stock));
                assertFalse(redis.opsForSet().isMember(members, "42"));
                assertEquals(1, db.queryForObject("SELECT stock FROM tb_seckill_voucher", Integer.class));
            }
            db.update("UPDATE tb_seckill_voucher SET end_time = NOW()");
            assertFalse(orders.seckillVoucher(vid).getSuccess());
        } finally {
            UserHolder.removeUser();
            ds.destroy();
            redis.delete(Arrays.asList(stock, members, owner));
            redis.opsForZSet().remove("seckill:reserved:orders", "101:42:" + vid, "102:42:" + vid);
            factory.destroy();
        }
    }

    private long claim(VoucherOrderServiceImpl service, TransactionTemplate tx, long id) {
        VoucherOrderReceipt receipt = tx.execute(t -> (VoucherOrderReceipt) service.orderNormalVoucher(id).getData());
        assertNotNull(receipt);
        return Long.parseLong(receipt.getOrderId());
    }
}

package com.hmdp.notification;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static com.hmdp.notification.NotificationTemplate.LISTING_EMAIL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "RUN_VOUCHER_RETURN_IT", matches = "true")
class ExternalNotificationIntegrationTest {
    @Test
    void fanoutUsesSubscriptionSnapshotAndSuppressesRetryAfterSendingFailure() throws Exception {
        SingleConnectionDataSource ds = new SingleConnectionDataSource(System.getenv("MYSQL_URL"),
                System.getenv("MYSQL_USERNAME"), System.getenv("MYSQL_PASSWORD"), true);
        try {
            JdbcTemplate db = new JdbcTemplate(ds);
            db.execute("CREATE TEMPORARY TABLE tb_shop (id BIGINT, name VARCHAR(50))");
            db.execute("CREATE TEMPORARY TABLE tb_shop_follow (id BIGINT,user_id BIGINT,shop_id BIGINT)");
            db.execute("CREATE TEMPORARY TABLE tb_notification_email (user_id BIGINT,email VARCHAR(80),binding_id CHAR(36),live BOOLEAN)");
            db.execute("CREATE TEMPORARY TABLE tb_voucher (id BIGINT,type INT,status INT,shop_id BIGINT,title VARCHAR(50),valid_until DATETIME)");
            db.execute("CREATE TEMPORARY TABLE tb_seckill_voucher (voucher_id BIGINT, stock INT,begin_time DATETIME,end_time DATETIME)");
            db.execute("CREATE TEMPORARY TABLE tb_notification_task (id BIGINT AUTO_INCREMENT PRIMARY KEY,template VARCHAR(48),"
                    + "business_id BIGINT,user_id BIGINT,follow_id BIGINT,binding_id CHAR(36),attempts INT DEFAULT 0,"
                    + "state VARCHAR(16) DEFAULT 'PENDING', retry_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3),"
                    + "finished_at DATETIME(3),last_error VARCHAR(96), UNIQUE KEY(template,business_id,user_id))");
            db.update("INSERT INTO tb_shop VALUES(1,'商铺')");
            db.update("INSERT INTO tb_voucher VALUES(2,1,1,1,'秒杀',NULL),(3,0,1,1,'普通',NULL),(4,1,2,1,'下架',NULL)");
            db.update("INSERT INTO tb_seckill_voucher VALUES(2,3,NOW(),NOW()+INTERVAL 1 DAY),"
                    + "(4,3,NOW(),NOW()+INTERVAL 1 DAY),(5,3,NOW(),NOW()+INTERVAL 1 DAY),(6,3,NOW(),NOW()+INTERVAL 1 DAY)");
            db.update("INSERT INTO tb_shop_follow VALUES(1,10,1),(2,20,1),(3,30,1),(4,40,2),(5,50,1)");
            db.update("INSERT INTO tb_notification_email VALUES(10,'a@example.org','a',0),(20,'b@example.org','b',0),"
                    + "(30,'c@example.org','c',0),(40,'d@example.org','d',0)");
            OrderNotificationService service = new OrderNotificationService(db);
            for (long id : new long[]{2,2,3,4}) service.recordListing(id);
            assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM tb_notification_task", Integer.class));
            db.update("UPDATE tb_shop_follow SET id=6 WHERE user_id=20");
            db.update("UPDATE tb_notification_email SET binding_id='new' WHERE user_id=30");
            NotificationGateway gateway = mock(NotificationGateway.class);
            when(gateway.acceptsMail("a@example.org")).thenReturn(true);
            when(gateway.sendMail(eq(LISTING_EMAIL), eq("a@example.org"), anyString(), anyString()))
                    .thenThrow(new IllegalStateException("test"));
            StringRedisTemplate redis = mock(StringRedisTemplate.class);
            @SuppressWarnings("unchecked")
            ValueOperations<String, String> values = mock(ValueOperations.class);
            when(redis.opsForValue()).thenReturn(values);
            Set<String> keys = new HashSet<>();
            when(values.setIfAbsent(anyString(), eq("1"), eq(Duration.ofMinutes(5))))
                    .thenAnswer(call -> keys.add(call.getArgument(0)));
            ListingEmailDelivery listingEmail = new ListingEmailDelivery(db, redis, gateway);
            ExternalNotificationWorker worker = new ExternalNotificationWorker(db, mock(NotificationPools.class), listingEmail,
                    new SeckillSmsDelivery(db, gateway));
            for (long id : db.queryForList("SELECT id FROM tb_notification_task", Long.class)) {
                worker.deliver(id, LISTING_EMAIL);
                worker.deliver(id, LISTING_EMAIL);
            }
            assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM tb_notification_task WHERE state='SKIPPED'", Integer.class));
            long retry = db.queryForObject("SELECT id FROM tb_notification_task WHERE state='PENDING' AND attempts=1", Long.class);
            db.update("UPDATE tb_notification_task SET retry_at=NOW(3) WHERE id=?", retry);
            worker.deliver(retry, LISTING_EMAIL);
            worker.deliver(retry, LISTING_EMAIL);
            assertEquals(2, db.queryForObject("SELECT attempts FROM tb_notification_task WHERE state='DEDUPLICATED'", Integer.class));
            verify(gateway).sendMail(eq(LISTING_EMAIL), eq("a@example.org"), anyString(), anyString());

            db.update("INSERT INTO tb_voucher VALUES(5,1,1,1,'秒杀',NULL),(6,1,1,1,'另一张券',NULL)");
            when(gateway.acceptsMail("b@example.org")).thenReturn(true);
            when(gateway.sendMail(eq(LISTING_EMAIL), eq("b@example.org"), anyString(), anyString()))
                    .thenReturn(NotificationGateway.Outcome.SENT);
            doReturn(NotificationGateway.Outcome.SENT).when(gateway)
                    .sendMail(eq(LISTING_EMAIL), eq("a@example.org"), anyString(), contains("另一张券"));
            service.recordListing(5);
            service.recordListing(6);
            for (long id : db.queryForList("SELECT id FROM tb_notification_task WHERE business_id IN (5,6)", Long.class)) {
                worker.deliver(id, LISTING_EMAIL);
            }
            assertEquals("DEDUPLICATED", db.queryForObject("SELECT state FROM tb_notification_task WHERE business_id=5 AND user_id=10", String.class));
            assertEquals("SENT", db.queryForObject("SELECT state FROM tb_notification_task WHERE business_id=5 AND user_id=20", String.class));
            assertEquals("SENT", db.queryForObject("SELECT state FROM tb_notification_task WHERE business_id=6 AND user_id=10", String.class));
        } finally {
            ds.destroy();
        }
    }
}

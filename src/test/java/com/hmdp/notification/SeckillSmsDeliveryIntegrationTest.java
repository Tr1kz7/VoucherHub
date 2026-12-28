package com.hmdp.notification;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static com.hmdp.notification.NotificationGateway.SmsAcceptance.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "RUN_VOUCHER_RETURN_IT", matches = "true")
class SeckillSmsDeliveryIntegrationTest {
    @Test
    void onlyConfirmedRejectionsAreResentAndInterruptedSendsAreReconciled() {
        SingleConnectionDataSource ds = new SingleConnectionDataSource(System.getenv("MYSQL_URL"),
                System.getenv("MYSQL_USERNAME"), System.getenv("MYSQL_PASSWORD"), true);
        try {
            JdbcTemplate db = new JdbcTemplate(ds);
            db.execute("CREATE TEMPORARY TABLE tb_user (id BIGINT PRIMARY KEY,phone VARCHAR(20))");
            db.execute("CREATE TEMPORARY TABLE tb_notification_task (id BIGINT PRIMARY KEY,template VARCHAR(48),"
                    + "business_id BIGINT,user_id BIGINT,state VARCHAR(16),attempts INT,sms_request_id VARCHAR(80),"
                    + "created_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3),retry_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3),"
                    + "finished_at DATETIME(3),last_error VARCHAR(96))");
            String phone = "19900000000";
            db.update("INSERT INTO tb_user VALUES(1,?)", phone);
            db.update("INSERT INTO tb_notification_task(id,template,business_id,user_id,state,attempts,sms_request_id) VALUES "
                    + "(1,'SECKILL_SMS',101,1,'PENDING',0,NULL),(2,'SECKILL_SMS',102,1,'PENDING',0,NULL),"
                    + "(3,'SECKILL_SMS',103,1,'SENDING',1,'interrupted'),(4,'SECKILL_SMS',104,1,'PENDING',1,NULL),"
                    + "(5,'SECKILL_SMS',105,1,'UNKNOWN',5,'last-attempt')");
            NotificationGateway gateway = mock(NotificationGateway.class);
            SeckillSmsDelivery delivery = new SeckillSmsDelivery(db, gateway);

            when(gateway.submitSeckillSms(eq(phone), anyString(), eq("101"))).thenAnswer(call -> {
                assertState(db, 1, "SENDING");
                assertEquals(requestId(db, 1), call.getArgument(1));
                return UNKNOWN;
            });
            delivery.deliver(1);
            assertState(db, 1, "UNKNOWN");
            String uncertain = requestId(db, 1);
            when(gateway.checkSmsAcceptance(uncertain)).thenReturn(UNKNOWN, ACCEPTED);
            delivery.deliver(1);
            assertState(db, 1, "UNKNOWN");
            makeDue(db, 1);
            delivery.deliver(1);
            assertState(db, 1, "SIMULATED");
            delivery.deliver(1);
            verify(gateway).submitSeckillSms(phone, uncertain, "101");

            when(gateway.submitSeckillSms(eq(phone), anyString(), eq("102"))).thenReturn(NOT_ACCEPTED, ACCEPTED);
            delivery.deliver(2);
            assertState(db, 2, "PENDING");
            String rejected = requestId(db, 2);
            delivery.deliver(2);
            assertEquals(rejected, requestId(db, 2));
            makeDue(db, 2);
            delivery.deliver(2);
            assertState(db, 2, "SIMULATED");
            assertNotEquals(rejected, requestId(db, 2));
            verify(gateway).submitSeckillSms(phone, rejected, "102");
            verify(gateway).submitSeckillSms(phone, requestId(db, 2), "102");

            assertTrue(delivery.dueTasks().contains(3L));
            when(gateway.checkSmsAcceptance("interrupted")).thenReturn(UNKNOWN);
            delivery.deliver(3);
            assertState(db, 3, "UNKNOWN");
            verify(gateway, never()).submitSeckillSms(eq(phone), anyString(), eq("103"));
            delivery.deliver(4);
            assertState(db, 4, "UNKNOWN");
            assertFalse(delivery.dueTasks().contains(4L));
            verify(gateway, never()).submitSeckillSms(eq(phone), anyString(), eq("104"));

            when(gateway.checkSmsAcceptance("last-attempt")).thenReturn(NOT_ACCEPTED);
            delivery.deliver(5);
            assertState(db, 5, "FAILED");
        } finally {
            ds.destroy();
        }
    }

    private static void makeDue(JdbcTemplate db, long id) {
        db.update("UPDATE tb_notification_task SET retry_at=NOW(3) WHERE id=?", id);
    }

    private static String requestId(JdbcTemplate db, long id) {
        return db.queryForObject("SELECT sms_request_id FROM tb_notification_task WHERE id=?", String.class, id);
    }

    private static void assertState(JdbcTemplate db, long id, String state) {
        assertEquals(state, db.queryForObject("SELECT state FROM tb_notification_task WHERE id=?", String.class, id));
    }
}

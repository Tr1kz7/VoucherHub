package com.hmdp.notification;

import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

import static com.hmdp.notification.NotificationGateway.SmsAcceptance;

/** 抢购短信先持久化发送请求号，再调用网关。受理结果不明时只查单。 */
@Component
@RequiredArgsConstructor
class SeckillSmsDelivery {
    private final JdbcTemplate db;
    private final NotificationGateway gateway;

    List<Long> dueTasks() {
        return db.queryForList("SELECT id FROM tb_notification_task WHERE template='SECKILL_SMS' "
                + "AND retry_at<=NOW(3) AND (state IN ('PENDING','SENDING') "
                + "OR (state='UNKNOWN' AND sms_request_id IS NOT NULL AND created_at>NOW()-INTERVAL 1 DAY)) "
                + "ORDER BY retry_at,id LIMIT 32", Long.class);
    }

    void deliver(long id) {
        List<Task> tasks = db.query("SELECT t.state,t.attempts,t.sms_request_id,t.business_id,u.phone,"
                        + "t.created_at>NOW()-INTERVAL 1 DAY AS recent "
                        + "FROM tb_notification_task t LEFT JOIN tb_user u ON u.id=t.user_id "
                        + "WHERE t.id=? AND t.template='SECKILL_SMS' AND t.retry_at<=NOW(3) "
                        + "AND t.state IN ('PENDING','SENDING','UNKNOWN')",
                (r, row) -> new Task(r.getString(1), r.getInt(2), r.getString(3),
                        r.getString(4), r.getString(5), r.getBoolean(6)), id);
        if (tasks.isEmpty()) return;
        Task task = tasks.get(0);
        if ("PENDING".equals(task.state)) {
            send(id, task);
        } else {
            reconcile(id, task);
        }
    }

    private void send(long id, Task task) {
        if (task.requestId == null && task.attempts > 0) {
            db.update("UPDATE tb_notification_task SET state='UNKNOWN',last_error='LegacySmsAttempt' "
                    + "WHERE id=? AND state='PENDING' AND attempts=? AND sms_request_id IS NULL", id, task.attempts);
            return;
        }
        if (!task.recent || task.phone == null) {
            db.update("UPDATE tb_notification_task SET state='SKIPPED',finished_at=NOW(3),last_error=NULL "
                    + "WHERE id=? AND state='PENDING' AND attempts=?", id, task.attempts);
            return;
        }
        String requestId = "notify-" + id + "-" + UUID.randomUUID();
        if (db.update("UPDATE tb_notification_task SET state='SENDING',sms_request_id=?,attempts=attempts+1,"
                        + "retry_at=NOW(3)+INTERVAL 90 SECOND,last_error=NULL "
                        + "WHERE id=? AND state='PENDING' AND retry_at<=NOW(3) AND attempts=?",
                requestId, id, task.attempts) != 1) return;

        SmsAcceptance result = gateway.submitSeckillSms(task.phone, requestId, task.orderId);
        if (result == SmsAcceptance.UNKNOWN) {
            db.update("UPDATE tb_notification_task SET state='UNKNOWN',retry_at=NOW(3),last_error='SmsAcceptanceUnknown' "
                    + "WHERE id=? AND sms_request_id=? AND state='SENDING'", id, requestId);
            return;
        }
        resolve(id, requestId, task.attempts + 1, result);
    }

    private void reconcile(long id, Task task) {
        if (task.requestId == null) return;
        // 到期的 SENDING 也走查单，覆盖进程来不及保存发送结果的情况。
        if (db.update("UPDATE tb_notification_task SET state='UNKNOWN',retry_at=NOW(3)+INTERVAL 30 SECOND,"
                        + "last_error='SmsAcceptanceUnknown' WHERE id=? AND sms_request_id=? "
                        + "AND state IN ('SENDING','UNKNOWN') AND retry_at<=NOW(3)", id, task.requestId) != 1) return;
        if (!task.recent) return;
        SmsAcceptance result = gateway.checkSmsAcceptance(task.requestId);
        if (result != SmsAcceptance.UNKNOWN) {
            resolve(id, task.requestId, task.attempts, result);
        }
    }

    private void resolve(long id, String requestId, int attempts, SmsAcceptance result) {
        if (result == SmsAcceptance.ACCEPTED) {
            db.update("UPDATE tb_notification_task SET state='SIMULATED',finished_at=NOW(3),last_error=NULL "
                    + "WHERE id=? AND sms_request_id=? AND state IN ('SENDING','UNKNOWN')", id, requestId);
            return;
        }
        db.update("UPDATE tb_notification_task SET state=IF(attempts>=5,'FAILED','PENDING'),"
                        + "finished_at=IF(attempts>=5,NOW(3),NULL),last_error='SmsNotAccepted',"
                        + "retry_at=TIMESTAMPADD(SECOND,?,NOW(3)) "
                        + "WHERE id=? AND sms_request_id=? AND state IN ('SENDING','UNKNOWN')",
                10 << Math.min(attempts, 6), id, requestId);
    }

    @Value
    private static class Task {
        String state;
        int attempts;
        String requestId;
        String orderId;
        String phone;
        boolean recent;
    }
}

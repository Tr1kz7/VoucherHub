package com.hmdp.notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.RejectedExecutionException;

import static com.hmdp.notification.NotificationTemplate.*;

/** 任务与业务数据同事务落库。只在工作线程可用时抢占，外部网络调用不占数据库事务。 */
@Slf4j
@Component
@RequiredArgsConstructor
class ExternalNotificationWorker {
    private final JdbcTemplate db;
    private final NotificationPools pools;
    private final ListingEmailDelivery listingEmail;
    private final SeckillSmsDelivery seckillSms;

    @Scheduled(fixedDelay = 2000, initialDelay = 3000)
    public void scan() {
        dispatch(SECKILL_SMS);
        dispatch(LISTING_EMAIL);
    }

    private void dispatch(NotificationTemplate template) {
        if (!pools.get(template).getQueue().isEmpty()) return;
        List<Long> ids = template == SECKILL_SMS ? seckillSms.dueTasks() :
                db.queryForList("SELECT id FROM tb_notification_task WHERE template=? AND state='PENDING' "
                        + "AND retry_at<=NOW(3) ORDER BY retry_at,id LIMIT 32", Long.class, template.name());
        for (Long id : ids) {
            try {
                pools.get(template).execute(() -> deliver(id, template));
            } catch (RejectedExecutionException full) {
                return;
            }
        }
    }

    void deliver(long id, NotificationTemplate template) {
        if (template == SECKILL_SMS) {
            seckillSms.deliver(id);
            return;
        }
        Integer attempt = db.queryForObject("SELECT attempts FROM tb_notification_task WHERE id=?", Integer.class, id);
        if (db.update("UPDATE tb_notification_task SET attempts=attempts+1,retry_at=NOW(3)+INTERVAL 90 SECOND "
                + "WHERE id=? AND template=? AND state='PENDING' AND retry_at<=NOW(3) AND attempts=?",
                id, template.name(), attempt) != 1) return;
        int current = attempt + 1;
        NotificationGateway.Outcome outcome;
        try {
            outcome = listingEmail.deliver(id);
        } catch (Exception failure) {
            String reason = failure.getClass().getSimpleName();
            log.warn("通知投递失败 id={} template={} attempt={} error={}", id, template, current, reason);
            db.update("UPDATE tb_notification_task SET state=IF(attempts>=5,'FAILED','PENDING'), "
                    + "finished_at=IF(attempts>=5,NOW(3),NULL),last_error=?,retry_at=TIMESTAMPADD(SECOND,?,NOW(3)) "
                    + "WHERE id=? AND attempts=? AND state='PENDING'", reason, 10 << Math.min(current, 6), id, current);
            return;
        }
        db.update("UPDATE tb_notification_task SET state=?,finished_at=NOW(3),last_error=NULL "
                + "WHERE id=? AND attempts=? AND state='PENDING'", outcome.name(), id, current);
    }
}

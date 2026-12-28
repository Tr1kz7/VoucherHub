package com.hmdp.notification;

import com.hmdp.entity.VoucherOrder;
import lombok.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 优惠券订单通知服务。
 *
 * 同一条数据库记录先作为待投递任务保存，消费者写入送达时间后，用户才能在站内信里查到。
 */
@Service
public class OrderNotificationService {
    public static final String TOPIC = "hmdp-notification-inbox";
    private static final int RETENTION_BATCH_SIZE = 500;

    private final JdbcTemplate jdbc;

    public OrderNotificationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void recordNormalOrderCreated(VoucherOrder order) {
        recordOrderCreated(order, NotificationTemplate.Event.NORMAL_CLAIM);
    }

    public void recordSeckillOrderCreated(VoucherOrder order) {
        recordOrderCreated(order, NotificationTemplate.Event.SECKILL_CLAIM);
    }

    /**
     * 在创建订单的事务中写入待投递任务。
     *
     * 订单和通知任务一起提交或回滚。数据库以订单号和渠道作为唯一约束。
     */
    private void recordOrderCreated(VoucherOrder order, NotificationTemplate.Event event) {
        for (NotificationTemplate template : NotificationTemplate.routes(event)) {
            if (template.channel == NotificationTemplate.Channel.INBOX) {
                jdbc.update("INSERT INTO tb_order_notification (order_id, user_id, voucher_id, channel, title, content) "
                                + "VALUES (?, ?, ?, 'INBOX', ?, ?) ON DUPLICATE KEY UPDATE order_id=order_id",
                        order.getId(), order.getUserId(), order.getVoucherId(), template.title, template.render(order.getId()));
            } else {
                jdbc.update("INSERT INTO tb_notification_task(template,business_id,user_id) VALUES(?,?,?) "
                        + "ON DUPLICATE KEY UPDATE business_id=business_id", template.name(), order.getId(), order.getUserId());
            }
        }
    }

    /** 在秒杀券上架事务中固定关注关系和邮箱绑定版本，避免后关注的用户收到历史通知。 */
    public void recordListing(long voucherId) {
        jdbc.update("INSERT INTO tb_notification_task(template,business_id,user_id,follow_id,binding_id) "
                + "SELECT ?,v.id,f.user_id,f.id,e.binding_id FROM tb_voucher v "
                + "JOIN tb_seckill_voucher sv ON sv.voucher_id=v.id "
                + "JOIN tb_shop_follow f ON f.shop_id=v.shop_id JOIN tb_notification_email e ON e.user_id=f.user_id "
                + "WHERE v.id=? AND v.type=1 AND v.status=1 AND sv.end_time>NOW() AND sv.stock>0 "
                + "AND (v.valid_until IS NULL OR v.valid_until>NOW()) ON DUPLICATE KEY UPDATE business_id=VALUES(business_id)",
                NotificationTemplate.LISTING_EMAIL.name(), voucherId);
    }

    /**
     * 分批查询尚未送达的任务，优先处理最早到达重试时间的记录。
     */
    List<Long> dueTasks() {
        return jdbc.queryForList("SELECT id FROM tb_order_notification WHERE channel = 'INBOX' "
                        + "AND delivered_at IS NULL AND retry_at <= CURRENT_TIMESTAMP(3) "
                        + "ORDER BY retry_at, id LIMIT 32",
                Long.class);
    }

    /**
     * 用条件更新抢占一次投递机会。
     *
     * 更新成功后将下一次可投递时间推迟 60 秒。若发布进程中途退出，任务到期后可以被重新领取。
     */
    boolean claim(long id) {
        return jdbc.update("UPDATE tb_order_notification "
                        + "SET attempts = attempts + 1, retry_at = DATE_ADD(CURRENT_TIMESTAMP(3), INTERVAL 60 SECOND) "
                        + "WHERE id = ? AND delivered_at IS NULL AND retry_at <= CURRENT_TIMESTAMP(3)", id) == 1;
    }

    /**
     * 在 Broker 确认发送成功后记录投递时间，站内信的可见状态由消费者更新。
     */
    void recordPublished(long id) {
        jdbc.update("UPDATE tb_order_notification SET published_at = CURRENT_TIMESTAMP(3), last_error = NULL "
                + "WHERE id = ?", id);
    }

    /**
     * 记录本轮投递失败的原因，任务到达重试时间后还会被扫描。
     */
    void recordPublishFailure(long id, String error) {
        jdbc.update("UPDATE tb_order_notification SET last_error = ? WHERE id = ? AND delivered_at IS NULL",
                error, id);
    }

    /**
     * 将任务标记为已送达，使其出现在站内信列表。
     *
     * 只有送达时间为空时才更新，重复消费同一个任务时会保留首次送达时间和已读状态。
     */
    void deliverInbox(long id) {
        jdbc.update("UPDATE tb_order_notification SET delivered_at = CURRENT_TIMESTAMP(3), last_error = NULL "
                + "WHERE id = ? AND channel = 'INBOX' AND delivered_at IS NULL", id);
    }

    /**
     * 按任务 ID 倒序查询当前用户已送达的站内信，每次最多返回 20 条。
     *
     * 首页不传 beforeId，翻页时传上一页最后一条站内信的 ID。
     */
    public List<InboxMessage> inbox(long userId, Long beforeId) {
        return jdbc.query("SELECT id, order_id, voucher_id, title, content, delivered_at, read_at "
                        + "FROM tb_order_notification WHERE user_id = ? AND channel = 'INBOX' "
                        + "AND delivered_at IS NOT NULL AND deleted_at IS NULL "
                        + "AND (? IS NULL OR id < ?) ORDER BY id DESC LIMIT 20",
                (result, row) -> new InboxMessage(
                        result.getString("id"), result.getString("order_id"), result.getString("voucher_id"),
                        result.getString("title"), result.getString("content"),
                        result.getObject("delivered_at", LocalDateTime.class),
                        result.getObject("read_at", LocalDateTime.class)),
                userId, beforeId, beforeId);
    }

    /**
     * 统计指定用户已送达且还没有标记已读的站内信。
     */
    public long unreadCount(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM tb_order_notification "
                        + "WHERE user_id = ? AND channel = 'INBOX' "
                        + "AND delivered_at IS NOT NULL AND deleted_at IS NULL AND read_at IS NULL",
                Long.class, userId);
    }

    /**
     * 标记当前用户自己的站内信为已读。重复请求会保留首次阅读时间。
     */
    public void markRead(long userId, long id) {
        jdbc.update("UPDATE tb_order_notification SET read_at = CURRENT_TIMESTAMP(3) "
                        + "WHERE id = ? AND user_id = ? AND channel = 'INBOX' "
                        + "AND delivered_at IS NOT NULL AND deleted_at IS NULL AND read_at IS NULL", id, userId);
    }

    public boolean deleteRead(long userId, long id) {
        return jdbc.update("UPDATE tb_order_notification SET deleted_at = CURRENT_TIMESTAMP(3) "
                        + "WHERE id = ? AND user_id = ? AND channel = 'INBOX' "
                        + "AND delivered_at IS NOT NULL AND read_at IS NOT NULL AND deleted_at IS NULL",
                id, userId) == 1;
    }

    /** 按数据库日期清理过期的已送达记录。尚未送达的任务仍由发布器重试。 */
    @Scheduled(initialDelay = 10_000, fixedDelay = 3_600_000)
    public void purgeExpiredInboxMessages() {
        int deleted;
        do {
            deleted = jdbc.update("DELETE FROM tb_order_notification "
                            + "WHERE channel = 'INBOX' AND delivered_at IS NOT NULL "
                            + "AND created_at < CURRENT_DATE - INTERVAL 180 DAY "
                            + "ORDER BY created_at, id LIMIT ?", RETENTION_BATCH_SIZE);
        } while (deleted == RETENTION_BATCH_SIZE);
    }

    /**
     * 返回给前端的站内信列表项。ID 按字符串传输，避免长整型订单号在浏览器中丢失精度。
     */
    @Value
    public static class InboxMessage {
        String id;
        String orderId;
        String voucherId;
        String title;
        String content;
        LocalDateTime deliveredAt;
        LocalDateTime readAt;
    }
}

package com.hmdp.notification;

import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.hmdp.notification.NotificationGateway.Outcome;
import static com.hmdp.notification.NotificationTemplate.LISTING_EMAIL;

/** 上架邮件责任链依次校验订阅资格、核对重复内容、调用邮件网关。 */
@Component
@RequiredArgsConstructor
class ListingEmailDelivery {
    private static final Duration CONTENT_WINDOW = Duration.ofMinutes(5);

    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final NotificationGateway gateway;

    Outcome deliver(long taskId) {
        boolean live = gateway.mailLive();
        return withEligibleEmail(taskId, live, email -> withNewContent(email, live,
                () -> gateway.sendMail(LISTING_EMAIL, email.recipient, "notify-" + taskId, email.content)));
    }

    private Outcome withEligibleEmail(long taskId, boolean live, Function<Email, Outcome> next) {
        // 取消再关注、解绑再绑定时版本变化，旧任务无法通过这里的订阅检查。
        List<Email> emails = db.query("SELECT e.email,s.name,v.title,sv.begin_time,sv.end_time FROM tb_notification_task t "
                        + "JOIN tb_shop_follow f ON f.id=t.follow_id AND f.user_id=t.user_id "
                        + "JOIN tb_notification_email e ON e.user_id=t.user_id AND e.binding_id=t.binding_id "
                        + "JOIN tb_shop s ON s.id=f.shop_id JOIN tb_voucher v ON v.id=t.business_id AND v.shop_id=s.id "
                        + "JOIN tb_seckill_voucher sv ON sv.voucher_id=v.id "
                        + "WHERE t.id=? AND e.live=? AND v.status=1 AND v.type=1 AND sv.stock>0 AND sv.end_time>NOW() "
                        + "AND (v.valid_until IS NULL OR v.valid_until>NOW())",
                (r, i) -> new Email(r.getString(1), LISTING_EMAIL.render(r.getString(2), r.getString(3),
                        r.getString(4), r.getString(5))), taskId, live);
        if (emails.isEmpty()) return Outcome.SKIPPED;
        Email email = emails.get(0);
        if (!gateway.acceptsMail(email.recipient)) return Outcome.SKIPPED;
        return next.apply(email);
    }

    private Outcome withNewContent(Email email, boolean live, Supplier<Outcome> next) {
        String identity = String.join("\0", LISTING_EMAIL.name(), email.recipient, LISTING_EMAIL.title, email.content);
        String key = "notify:mail-content:" + live + ':'
                + DigestUtils.md5DigestAsHex(identity.getBytes(StandardCharsets.UTF_8));
        Boolean first = redis.opsForValue().setIfAbsent(key, "1", CONTENT_WINDOW);
        if (Boolean.FALSE.equals(first)) return Outcome.DEDUPLICATED;
        if (first == null) throw new IllegalStateException("无法确认上架邮件的去重结果");
        // 上架邮件允许错过补发，发送失败也保留去重窗口。
        return next.get();
    }

    @Value
    private static class Email {
        String recipient;
        String content;
    }
}

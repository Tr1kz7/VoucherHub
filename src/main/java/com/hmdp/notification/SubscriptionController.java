package com.hmdp.notification;

import com.hmdp.dto.Result;
import com.hmdp.exception.BusinessException;
import com.hmdp.utils.UserHolder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/subscriptions")
@RequiredArgsConstructor
public class SubscriptionController {
    private final JdbcTemplate db;
    private final VerificationService verification;
    private final NotificationGateway gateway;

    private long user() {
        return UserHolder.getUser().getId();
    }

    @GetMapping("/shops/{id}")
    public Result follows(@PathVariable long id) {
        return Result.ok(db.queryForObject("SELECT EXISTS(SELECT 1 FROM tb_shop_follow WHERE user_id=? AND shop_id=?)",
                Boolean.class, user(), id));
    }

    @GetMapping("/shops")
    public Result list() {
        return Result.ok(db.queryForList("SELECT s.id,s.name FROM tb_shop_follow f JOIN tb_shop s ON s.id=f.shop_id "
                + "WHERE f.user_id=? ORDER BY f.id DESC", user()));
    }

    @PutMapping("/shops/{id}")
    public Result follow(@PathVariable long id) {
        if (!db.queryForObject("SELECT EXISTS(SELECT 1 FROM tb_shop WHERE id=?)", Boolean.class, id)) {
            return Result.fail("商铺不存在");
        }
        db.update("INSERT INTO tb_shop_follow(user_id,shop_id) VALUES(?,?) ON DUPLICATE KEY UPDATE id=id", user(), id);
        return Result.ok(true);
    }

    @DeleteMapping("/shops/{id}")
    public Result unfollow(@PathVariable long id) {
        db.update("DELETE FROM tb_shop_follow WHERE user_id=? AND shop_id=?", user(), id);
        return Result.ok(false);
    }

    @GetMapping("/email")
    public Result email() {
        List<String> emails = db.queryForList("SELECT email FROM tb_notification_email WHERE user_id=? AND live=?",
                String.class, user(), gateway.mailLive());
        return Result.ok(Collections.singletonMap("email", emails.isEmpty() ? "" : emails.get(0)));
    }

    @PostMapping("/email/code")
    public Result send(@RequestBody Binding input) {
        return verification.sendBinding(user(), input.address());
    }

    @PutMapping("/email")
    public Result bind(@RequestBody Binding input) {
        String email = input.address();
        if (!verification.verifyBinding(user(), email, input.code)) return Result.fail("验证码无效或已过期");
        try {
            if (db.update("UPDATE tb_notification_email SET email=?,binding_id=?,live=?,verified_at=NOW(3) WHERE user_id=?",
                    email, UUID.randomUUID().toString(), gateway.mailLive(), user()) == 0) {
                db.update("INSERT INTO tb_notification_email(user_id,email,binding_id,live) VALUES(?,?,?,?)",
                        user(), email, UUID.randomUUID().toString(), gateway.mailLive());
            }
        } catch (DuplicateKeyException conflict) {
            return Result.fail("邮箱已绑定，请先解绑");
        }
        return Result.ok();
    }

    @DeleteMapping("/email")
    public Result unbind() {
        db.update("DELETE FROM tb_notification_email WHERE user_id=?", user());
        return Result.ok();
    }

    @Data
    public static class Binding {
        private String email;
        private String code;

        String address() {
            String value = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
            if (value.length() > 254 || !value.matches("[a-z0-9_+.-]+@[a-z0-9-]+(\\.[a-z0-9-]+)+")) {
                throw new BusinessException("请填写有效邮箱");
            }
            return value;
        }
    }
}

package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class VoucherWalletService {
    private static final long WINDOW_SECONDS = Duration.ofDays(3).getSeconds();
    private final JdbcTemplate jdbc;

    @Value
    public static class WalletItem {
        String orderId;
        String shopId;
        String shopName;
        String title;
        String rules;
        long actualValue;
        int type;
        int status;
        LocalDateTime validUntil;
        LocalDateTime createTime;
        LocalDateTime useTime;
        LocalDateTime returnTime;
        boolean expiringSoon;
        Long refreshAfterSeconds;
    }

    public Result list(int status) {
        String filter;
        String order = "o.create_time DESC, o.id DESC";
        switch (status) {
            case 1:
                filter = "o.status = 1 AND (v.valid_until IS NULL OR v.valid_until > NOW())";
                order = "v.valid_until IS NULL, v.valid_until ASC, " + order;
                break;
            case 2:
                filter = "o.status = 2 AND o.use_time >= NOW() - INTERVAL 3 DAY";
                break;
            case 3:
                filter = "o.status = 3 AND o.return_time >= NOW() - INTERVAL 3 DAY";
                break;
            case 4:
                // 即使过期任务尚未运行，也按实际截止时间计算展示期限。
                filter = "o.status IN (1, 4) AND v.valid_until BETWEEN NOW() - INTERVAL 3 DAY AND NOW()";
                break;
            default:
                return Result.fail("无效的领券状态");
        }
        return Result.ok(jdbc.query("SELECT o.id, v.shop_id, s.name, v.title, v.actual_value, v.type, "
                        + "v.rules, v.valid_until, o.create_time, o.use_time, o.return_time, NOW() AS server_now "
                        + "FROM tb_voucher_order o JOIN tb_voucher v ON v.id = o.voucher_id "
                        + "LEFT JOIN tb_shop s ON s.id = v.shop_id WHERE o.user_id = ? "
                        + "AND " + filter + " ORDER BY " + order,
                (rs, row) -> {
                    LocalDateTime until = rs.getObject("valid_until", LocalDateTime.class);
                    LocalDateTime used = rs.getObject("use_time", LocalDateTime.class);
                    LocalDateTime returned = rs.getObject("return_time", LocalDateTime.class);
                    LocalDateTime event = status == 2 ? used : status == 3 ? returned : until;
                    LocalDateTime now = rs.getObject("server_now", LocalDateTime.class);
                    boolean soon = status == 1 && until != null && until.isBefore(now.plusSeconds(WINDOW_SECONDS));
                    Long refresh = null;
                    if (event != null) {
                        // 与 SQL 共用数据库时钟，刚好 72 小时的下一秒才改变提示或隐藏记录。
                        long seconds = Duration.between(now, event).getSeconds();
                        if (status != 1) refresh = seconds + WINDOW_SECONDS + 1;
                        else refresh = soon ? seconds : seconds - WINDOW_SECONDS + 1;
                    }
                    return new WalletItem(rs.getString("id"), rs.getString("shop_id"), rs.getString("name"),
                            rs.getString("title"), rs.getString("rules"), rs.getLong("actual_value"),
                            rs.getInt("type"), status, until,
                            rs.getObject("create_time", LocalDateTime.class), used, returned, soon, refresh);
                }, UserHolder.getUser().getId()));
    }

    // 仅供已鉴权的商户服务调用，不向用户端开放自助核销。
    public boolean redeem(long shopId, long orderId) {
        return jdbc.update("UPDATE tb_voucher_order o JOIN tb_voucher v ON v.id = o.voucher_id "
                + "SET o.status = 2, o.use_time = NOW() WHERE o.id = ? AND v.shop_id = ? "
                + "AND o.status = 1 AND (v.valid_until IS NULL OR v.valid_until > NOW())",
                orderId, shopId) == 1;
    }

    @Scheduled(fixedDelay = 60000)
    public void expire() {
        jdbc.update("UPDATE tb_voucher_order o JOIN tb_voucher v ON v.id = o.voucher_id "
                + "SET o.status = 4 WHERE o.status = 1 AND v.valid_until <= NOW()");
    }
}

package com.hmdp.notification;

import com.hmdp.dto.Result;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站内信接口。
 *
 * 从登录上下文取得用户 ID，查询和更新都限定在当前用户范围内。
 */
@RestController
@RequestMapping("/inbox")
public class InboxController {
    private final OrderNotificationService notifications;

    public InboxController(OrderNotificationService notifications) {
        this.notifications = notifications;
    }

    /**
     * 查询站内信列表。翻页时传入上一页最后一条站内信的 ID。
     */
    @GetMapping
    public Result list(@RequestParam(required = false) Long beforeId) {
        return Result.ok(notifications.inbox(UserHolder.getUser().getId(), beforeId));
    }

    /**
     * 查询当前用户的未读站内信数量。
     */
    @GetMapping("/unread-count")
    public Result unreadCount() {
        return Result.ok(notifications.unreadCount(UserHolder.getUser().getId()));
    }

    /**
     * 根据站内信 ID 标记已读，更新时同时校验用户归属。
     */
    @PutMapping("/{id}/read")
    public Result markRead(@PathVariable long id) {
        notifications.markRead(UserHolder.getUser().getId(), id);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result deleteRead(@PathVariable long id) {
        boolean deleted = notifications.deleteRead(UserHolder.getUser().getId(), id);
        return deleted ? Result.ok() : Result.fail("没有可删除的已读消息");
    }
}

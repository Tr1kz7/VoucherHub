package com.hmdp.notification;

import java.util.EnumSet;

/** 每个模板只对应一种业务事件和一个渠道，参数顺序由事件定义。 */
public enum NotificationTemplate {
    LOGIN_SMS(Event.LOGIN, Channel.SMS, "登录验证", "登录验证码 %s，2 分钟内有效。"),
    BIND_EMAIL(Event.BIND_EMAIL, Channel.EMAIL, "确认你的券券通邮箱", "邮箱验证码 %s，5 分钟内有效。如非本人操作，请忽略。"),
    NORMAL_INBOX(Event.NORMAL_CLAIM, Channel.INBOX, "普通券领取成功", "你的普通券已领取，领取编号 %s。"),
    SECKILL_INBOX(Event.SECKILL_CLAIM, Channel.INBOX, "秒杀券领取成功", "你的秒杀券已领取，领取编号 %s。"),
    SECKILL_SMS(Event.SECKILL_CLAIM, Channel.SMS, "秒杀券领取成功", "你的秒杀券已领取，领取编号 %s。"),
    LISTING_EMAIL(Event.SECKILL_LISTED, Channel.EMAIL, "关注的商铺上新了秒杀券",
            "你关注的「%s」新上架了「%s」。\n抢购时间：%s 至 %s（北京时间）。\n请到券券通商铺详情查看。\n如不再接收提醒，可取消关注或在个人资料解绑邮箱。");

    public enum Event { LOGIN, BIND_EMAIL, NORMAL_CLAIM, SECKILL_CLAIM, SECKILL_LISTED }
    public enum Channel { SMS, EMAIL, INBOX }

    final Event event;
    final Channel channel;
    final String title;
    private final String pattern;

    NotificationTemplate(Event event, Channel channel, String title, String pattern) {
        this.event = event;
        this.channel = channel;
        this.title = title;
        this.pattern = pattern;
    }

    String render(Object... arguments) {
        return String.format(pattern, arguments);
    }

    static EnumSet<NotificationTemplate> routes(Event event) {
        EnumSet<NotificationTemplate> templates = EnumSet.noneOf(NotificationTemplate.class);
        for (NotificationTemplate template : values()) {
            if (template.event == event) templates.add(template);
        }
        return templates;
    }
}

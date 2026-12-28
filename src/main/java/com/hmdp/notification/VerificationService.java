package com.hmdp.notification;

import com.hmdp.dto.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.*;

import static com.hmdp.constant.RedisConstants.*;
import static com.hmdp.notification.NotificationTemplate.*;

@Service
@RequiredArgsConstructor
public class VerificationService {
    private final StringRedisTemplate redis;
    private final NotificationGateway gateway;
    private final NotificationPools pools;
    private final SecureRandom random = new SecureRandom();

    // 在一次 Redis 操作中验证并消费，防止同一验证码被并发重放。
    private static final DefaultRedisScript<Long> VERIFY = new DefaultRedisScript<>(
            "local code=redis.call('get',KEYS[1]); if not code then return 0 end; "
            + "if code==ARGV[1] then redis.call('del',KEYS[1]); return 1 end; "
            + "local k=KEYS[1]..':errors'; if redis.call('incr',k)>=5 then redis.call('del',KEYS[1]) end; "
            + "redis.call('expire',k,300); return 0", Long.class);

    public Result sendLogin(String phone) {
        return issue(LOGIN_SMS, phone, LOGIN_CODE_KEY + phone, LOGIN_CODE_TTL);
    }

    public boolean verifyLogin(String phone, String code) {
        return consume(LOGIN_CODE_KEY + phone, code);
    }

    Result sendBinding(long user, String address) {
        if (!reserve("bind:user:" + user)) return Result.fail("请在 60 秒后再试");
        return issue(BIND_EMAIL, address, bindingKey(user, address), 5);
    }

    boolean verifyBinding(long user, String address, String code) {
        return consume(bindingKey(user, address), code);
    }

    private String bindingKey(long user, String address) {
        return "notify:bind:" + gateway.mailLive() + ":" + user + ":" + address;
    }

    private boolean consume(String key, String code) {
        return code != null && code.matches("[0-9]{6}")
                && Long.valueOf(1).equals(redis.execute(VERIFY, Collections.singletonList(key), code));
    }

    private boolean reserve(String key) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("notify:cooldown:" + key, "1", 60, TimeUnit.SECONDS));
    }

    private Result issue(NotificationTemplate template, String recipient, String key, long minutes) {
        if (!reserve(template + ":" + recipient)) return Result.fail("请在 60 秒后再试");
        String code = Integer.toString(100000 + random.nextInt(900000));
        Future<NotificationGateway.Outcome> future = null;
        try {
            future = pools.get(template).submit(() -> gateway.send(template, recipient, UUID.randomUUID().toString(), code));
            NotificationGateway.Outcome outcome = future.get(12, TimeUnit.SECONDS);
            if (outcome == NotificationGateway.Outcome.SKIPPED) {
                return Result.fail("当前仅允许配置的测试账号接收验证码");
            }
            redis.delete(key + ":errors");
            redis.opsForValue().set(key, code, minutes, TimeUnit.MINUTES);
            return Result.ok(Collections.singletonMap("simulated", outcome == NotificationGateway.Outcome.SIMULATED));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RejectedExecutionException e) {
            // 不将第三方响应或凭证返回给用户。
        }
        if (future != null) future.cancel(true);
        return Result.fail("验证码发送失败，请稍后重试");
    }
}

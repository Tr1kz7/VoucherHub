package com.hmdp.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import static com.hmdp.notification.NotificationTemplate.*;

@Slf4j
@Component
class NotificationGateway {
    enum Outcome { SENT, SIMULATED, SKIPPED, DEDUPLICATED }
    enum SmsAcceptance { ACCEPTED, NOT_ACCEPTED, UNKNOWN }

    private static final String SMS_URL = "http://127.0.0.1:8092";
    private final Environment env;
    private final RestTemplate sms;
    private final ObjectMapper json = new ObjectMapper();
    private final JavaMailSenderImpl mail = new JavaMailSenderImpl();

    NotificationGateway(Environment env) {
        this.env = env;
        SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
        http.setConnectTimeout(1000);
        http.setReadTimeout(3000);
        // 流式写入，避免 HttpURLConnection 在请求可能已受理时透明重传 POST。
        http.setBufferRequestBody(false);
        sms = new RestTemplate(http);
        if (mailLive()) {
            mail.setHost(required("SMTP_HOST"));
            mail.setPort(Integer.parseInt(env.getProperty("SMTP_PORT", "465")));
            mail.setUsername(required("SMTP_USERNAME"));
            mail.setPassword(required("SMTP_PASSWORD"));
            mail.setDefaultEncoding("UTF-8");
            Properties props = mail.getJavaMailProperties();
            props.setProperty("mail.smtp.auth", "true");
            props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
            boolean ssl = env.getProperty("SMTP_SSL", Boolean.class, true);
            props.setProperty("mail.smtp.ssl.enable", String.valueOf(ssl));
            props.setProperty("mail.smtp.starttls.enable", String.valueOf(!ssl));
            props.setProperty("mail.smtp.starttls.required", String.valueOf(!ssl));
            for (String key : new String[]{"connectiontimeout", "timeout", "writetimeout"}) {
                props.setProperty("mail.smtp." + key, "5000");
            }
        }
    }

    boolean mailLive() {
        return env.getProperty("SMTP_ENABLED", Boolean.class, false);
    }

    private String required(String name) {
        String value = env.getProperty(name);
        if (!StringUtils.hasText(value)) throw new IllegalStateException("缺少通知配置 " + name);
        return value;
    }

    Outcome send(NotificationTemplate template, String recipient, String key, String... args) {
        if (template.channel == Channel.SMS) {
            JsonNode result = submitSms(template, recipient, key, args);
            if (result == null || !result.path("accepted").asBoolean()) {
                throw new IllegalStateException("模拟短信未受理");
            }
            return Outcome.SIMULATED;
        }
        return sendMail(template, recipient, key, template.render((Object[]) args));
    }

    SmsAcceptance submitSeckillSms(String recipient, String requestId, String orderId) {
        try {
            JsonNode result = submitSms(SECKILL_SMS, recipient, requestId, orderId);
            return result != null && result.path("accepted").isBoolean() && result.path("accepted").booleanValue()
                    ? SmsAcceptance.ACCEPTED : SmsAcceptance.UNKNOWN;
        } catch (RestClientResponseException error) {
            if (error.getRawStatusCode() != 503) return SmsAcceptance.UNKNOWN;
            try {
                return acceptance(json.readTree(error.getResponseBodyAsByteArray())) == SmsAcceptance.NOT_ACCEPTED
                        ? SmsAcceptance.NOT_ACCEPTED : SmsAcceptance.UNKNOWN;
            } catch (IOException invalidResponse) {
                return SmsAcceptance.UNKNOWN;
            }
        } catch (RestClientException error) {
            return SmsAcceptance.UNKNOWN;
        }
    }

    SmsAcceptance checkSmsAcceptance(String requestId) {
        try {
            return acceptance(sms.postForObject(SMS_URL + "/status", Collections.singletonMap("id", requestId), JsonNode.class));
        } catch (RestClientException error) {
            return SmsAcceptance.UNKNOWN;
        }
    }

    private SmsAcceptance acceptance(JsonNode result) {
        if (result == null) return SmsAcceptance.UNKNOWN;
        switch (result.path("status").asText()) {
            case "ACCEPTED": return SmsAcceptance.ACCEPTED;
            case "NOT_ACCEPTED": return SmsAcceptance.NOT_ACCEPTED;
            default: return SmsAcceptance.UNKNOWN;
        }
    }

    private JsonNode submitSms(NotificationTemplate template, String recipient, String key, String... args) {
        Map<String, String> body = new HashMap<>();
        body.put("id", key);
        body.put("phone", recipient);
        body.put("type", template.name());
        body.put("content", template.render((Object[]) args));
        return sms.postForObject(SMS_URL + "/send", body, JsonNode.class);
    }

    boolean acceptsMail(String recipient) {
        String allowed = env.getProperty("SMTP_TEST_RECIPIENT", "");
        return !mailLive() || allowed.equalsIgnoreCase(recipient) || "*".equals(allowed);
    }

    Outcome sendMail(NotificationTemplate template, String recipient, String key, String content) {
        if (!mailLive()) {
            log.debug("本地模拟 {} [{}] {}", template, key, content);
            return Outcome.SIMULATED;
        }
        if (!acceptsMail(recipient)) return Outcome.SKIPPED;
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(mail.getUsername());
        message.setTo(recipient);
        message.setSubject(template.title);
        message.setText(content);
        mail.send(message);
        return Outcome.SENT;
    }
}

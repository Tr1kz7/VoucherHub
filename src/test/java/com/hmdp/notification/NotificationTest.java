package com.hmdp.notification;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.HttpServerErrorException;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import java.util.EnumSet;

import static com.hmdp.notification.NotificationTemplate.*;
import static com.hmdp.notification.NotificationGateway.SmsAcceptance.*;
import static org.junit.jupiter.api.Assertions.*;

class NotificationTest {
    @Test
    void onlyRequestedChannelsParticipate() {
        assertEquals(EnumSet.of(LOGIN_SMS), routes(Event.LOGIN));
        assertEquals(EnumSet.of(NORMAL_INBOX), routes(Event.NORMAL_CLAIM));
        assertEquals(EnumSet.of(SECKILL_INBOX, SECKILL_SMS), routes(Event.SECKILL_CLAIM));
        assertEquals(EnumSet.of(LISTING_EMAIL), routes(Event.SECKILL_LISTED));
        assertEquals(EnumSet.of(BIND_EMAIL), routes(Event.BIND_EMAIL));
    }

    @Test
    void poolsAreIsolatedAndBounded() {
        NotificationPools pools = new NotificationPools();
        try {
            assertNotSame(pools.get(LOGIN_SMS), pools.get(SECKILL_SMS));
            assertNotSame(pools.get(BIND_EMAIL), pools.get(LISTING_EMAIL));
            assertEquals(32, pools.get(LISTING_EMAIL).getQueue().remainingCapacity());
        } finally {
            pools.stop();
        }
    }

    @Test
    void smsAlwaysStaysLocalEvenWithLiveMail() {
        NotificationGateway gateway = new NotificationGateway(mailSettings());
        MockRestServiceServer mock = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(gateway, "sms")).build();
        for (String type : new String[]{"LOGIN_SMS", "SECKILL_SMS"}) {
            mock.expect(requestTo("http://127.0.0.1:8092/send"))
                    .andExpect(jsonPath("$.type").value(type))
                    .andExpect(jsonPath("$.phone").value("19900000000"))
                    .andRespond(withSuccess("{\"accepted\":true}", MediaType.APPLICATION_JSON));
        }
        mock.expect(requestTo("http://127.0.0.1:8092/send")).andRespond(withServerError());
        assertEquals(NotificationGateway.Outcome.SIMULATED, gateway.send(LOGIN_SMS, "19900000000", "1", "123456"));
        assertEquals(NotificationGateway.Outcome.SIMULATED, gateway.send(SECKILL_SMS, "19900000000", "2", "123"));
        assertThrows(HttpServerErrorException.class, () -> gateway.send(SECKILL_SMS, "19900000000", "3", "124"));
        mock.verify();
    }

    @Test
    void gatewayDefaultsToLocalOnlyAndRestrictsLiveAddresses() {
        NotificationGateway local = new NotificationGateway(new MockEnvironment());
        assertEquals(NotificationGateway.Outcome.SIMULATED, local.send(BIND_EMAIL, "test@example.com", "1", "123456"));
        NotificationGateway live = new NotificationGateway(mailSettings());
        assertEquals(NotificationGateway.Outcome.SKIPPED, live.send(BIND_EMAIL, "other@example.com", "2", "000000"));
    }

    @Test
    void smsGatewayRetriesOnlyExplicitRejectionsAndQueriesAmbiguousResults() {
        NotificationGateway gateway = new NotificationGateway(new MockEnvironment());
        MockRestServiceServer mock = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(gateway, "sms")).build();
        String sendUrl = "http://127.0.0.1:8092/send";
        String statusUrl = "http://127.0.0.1:8092/status";
        mock.expect(requestTo(sendUrl)).andRespond(withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON).body("{\"status\":\"NOT_ACCEPTED\"}"));
        mock.expect(requestTo(sendUrl)).andRespond(withServerError());
        mock.expect(requestTo(sendUrl)).andRespond(request -> { throw new java.net.SocketTimeoutException(); });
        mock.expect(requestTo(statusUrl)).andExpect(jsonPath("$.id").value("r3"))
                .andRespond(withSuccess("{\"status\":\"ACCEPTED\"}", MediaType.APPLICATION_JSON));
        mock.expect(requestTo(statusUrl)).andRespond(withSuccess("{\"status\":\"UNKNOWN\"}", MediaType.APPLICATION_JSON));
        mock.expect(requestTo(statusUrl)).andRespond(withServerError());

        String phone = "19900000000";
        assertEquals(NOT_ACCEPTED, gateway.submitSeckillSms(phone, "r1", "123"));
        assertEquals(UNKNOWN, gateway.submitSeckillSms(phone, "r2", "123"));
        assertEquals(UNKNOWN, gateway.submitSeckillSms(phone, "r3", "123"));
        assertEquals(ACCEPTED, gateway.checkSmsAcceptance("r3"));
        assertEquals(UNKNOWN, gateway.checkSmsAcceptance("r4"));
        assertEquals(UNKNOWN, gateway.checkSmsAcceptance("r5"));
        mock.verify();
    }

    private MockEnvironment mailSettings() {
        return new MockEnvironment().withProperty("SMTP_ENABLED", "true").withProperty("SMTP_HOST", "localhost")
                .withProperty("SMTP_USERNAME", "test@example.com").withProperty("SMTP_PASSWORD", "example")
                .withProperty("SMTP_TEST_RECIPIENT", "one@example.com");
    }
}

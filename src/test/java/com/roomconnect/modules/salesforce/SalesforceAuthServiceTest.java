package com.roomconnect.modules.salesforce;

import com.roomconnect.services.SalesforceAuthService;
import com.roomconnect.shared.config.SalesforceProperties;
import com.roomconnect.shared.exception.SalesforcePermanentException;
import com.roomconnect.shared.exception.SalesforceTransientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SalesforceAuthServiceTest {

    private MockRestServiceServer server;
    private SalesforceProperties properties;
    private MutableClock clock;
    private SalesforceAuthService authService;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();

        properties = new SalesforceProperties();
        properties.setEnabled(true);
        properties.setLoginUrl("https://login.salesforce.com");
        properties.setClientId("client-id-123");
        properties.setClientSecret("client-secret-xyz");
        properties.setTokenTtl(Duration.ofMinutes(15));

        clock = new MutableClock(Instant.parse("2026-12-07T12:00:00Z"));
        authService = new SalesforceAuthService(builder.build(), properties, clock);
    }

    @Test
    void getToken_returnsAccessTokenAndCachesIt() {
        server.expect(once(), requestTo("https://login.salesforce.com/services/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andRespond(withSuccess("""
                        {
                          "access_token": "tok-1",
                          "instance_url": "https://my-org.my.salesforce.com/",
                          "token_type": "Bearer",
                          "expires_in": 900
                        }
                        """, MediaType.APPLICATION_JSON));

        SalesforceAuthService.SalesforceToken first = authService.getToken();
        SalesforceAuthService.SalesforceToken second = authService.getToken();

        assertEquals("tok-1", first.accessToken());
        assertEquals("https://my-org.my.salesforce.com", first.instanceUrl());
        assertEquals("tok-1", second.accessToken());
        server.verify();
    }

    @Test
    void getToken_whenExpired_reacquiresToken() {
        server.expect(times(2), requestTo("https://login.salesforce.com/services/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "access_token": "tok-fresh",
                          "instance_url": "https://my-org.my.salesforce.com",
                          "token_type": "Bearer",
                          "expires_in": 300
                        }
                        """, MediaType.APPLICATION_JSON));

        authService.getToken();
        clock.advance(Duration.ofMinutes(10));
        SalesforceAuthService.SalesforceToken refreshed = authService.getToken();

        assertEquals("tok-fresh", refreshed.accessToken());
        server.verify();
    }

    @Test
    void getToken_afterInvalidate_reacquiresToken() {
        server.expect(times(2), requestTo("https://login.salesforce.com/services/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "access_token": "tok-new",
                          "instance_url": "https://my-org.my.salesforce.com",
                          "token_type": "Bearer"
                        }
                        """, MediaType.APPLICATION_JSON));

        authService.getToken();
        authService.invalidateToken();
        SalesforceAuthService.SalesforceToken reacquired = authService.getToken();

        assertEquals("tok-new", reacquired.accessToken());
        server.verify();
    }

    @Test
    void getToken_whenInvalidCredentials_throwsPermanentException() {
        server.expect(once(), requestTo("https://login.salesforce.com/services/oauth2/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("{\"error\":\"invalid_client\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        assertThrows(SalesforcePermanentException.class, () -> authService.getToken());
        server.verify();
    }

    @Test
    void getToken_whenServerError_throwsTransientException() {
        server.expect(once(), requestTo("https://login.salesforce.com/services/oauth2/token"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThrows(SalesforceTransientException.class, () -> authService.getToken());
        server.verify();
    }

    @Test
    void getToken_whenTimeout_throwsTransientException() {
        server.expect(once(), requestTo("https://login.salesforce.com/services/oauth2/token"))
                .andRespond(request -> {
                    throw new ResourceAccessException("Read timed out");
                });

        assertThrows(SalesforceTransientException.class, () -> authService.getToken());
        server.verify();
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration duration) {
            current.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}

package com.roomconnect.services;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.roomconnect.shared.config.SalesforceProperties;
import com.roomconnect.shared.exception.SalesforcePermanentException;
import com.roomconnect.shared.exception.SalesforceTransientException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Manages Salesforce OAuth 2.0 Client Credentials authentication and in-memory token caching.
 */
@Slf4j
@Service
public class SalesforceAuthService {

    private static final Duration EXPIRY_SAFETY_BUFFER = Duration.ofSeconds(60);

    private final RestClient restClient;
    private final SalesforceProperties properties;
    private final Clock clock;
    private final ReentrantLock tokenLock = new ReentrantLock();

    private volatile SalesforceToken cachedToken;

    @Autowired
    public SalesforceAuthService(
            @Qualifier("salesforceRestClient") RestClient restClient,
            SalesforceProperties properties) {
        this(restClient, properties, Clock.systemUTC());
    }

    public SalesforceAuthService(
            RestClient restClient,
            SalesforceProperties properties,
            Clock clock) {
        this.restClient = restClient;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Returns a valid cached Salesforce token, or acquires a new one if absent or expired.
     */
    public SalesforceToken getToken() {
        SalesforceToken current = cachedToken;
        if (isValid(current)) {
            return current;
        }

        tokenLock.lock();
        try {
            current = cachedToken;
            if (isValid(current)) {
                return current;
            }
            return fetchAndCacheToken();
        } finally {
            tokenLock.unlock();
        }
    }

    /**
     * Invalidates the cached token (e.g. after receiving HTTP 401 from Salesforce).
     */
    public void invalidateToken() {
        cachedToken = null;
    }

    /**
     * Forces re-acquisition of a fresh OAuth token from Salesforce.
     */
    public SalesforceToken refreshToken() {
        tokenLock.lock();
        try {
            cachedToken = null;
            return fetchAndCacheToken();
        } finally {
            tokenLock.unlock();
        }
    }

    private boolean isValid(SalesforceToken token) {
        return token != null && clock.instant().isBefore(token.expiresAt());
    }

    private SalesforceToken fetchAndCacheToken() {
        String tokenEndpoint = normalizeBaseUrl(properties.getLoginUrl()) + "/services/oauth2/token";

        MultiValueMap<String, String> formBody = new LinkedMultiValueMap<>();
        formBody.add("grant_type", "client_credentials");
        formBody.add("client_id", properties.getClientId());
        formBody.add("client_secret", properties.getClientSecret());

        try {
            OAuthTokenResponse response = restClient.post()
                    .uri(tokenEndpoint)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(formBody)
                    .retrieve()
                    .body(OAuthTokenResponse.class);

            if (response == null
                    || isBlank(response.accessToken())
                    || isBlank(response.instanceUrl())) {
                throw new SalesforcePermanentException(
                        "Salesforce OAuth response missing access_token or instance_url", 502);
            }

            Duration ttl = resolveTtl(response.expiresIn());
            Instant expiresAt = clock.instant().plus(ttl);
            SalesforceToken token = new SalesforceToken(
                    response.accessToken(),
                    normalizeBaseUrl(response.instanceUrl()),
                    expiresAt
            );
            this.cachedToken = token;
            log.debug("Acquired Salesforce OAuth access token (instance={}, expiresAt={})",
                    token.instanceUrl(), expiresAt);
            return token;
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 429 || status >= 500) {
                log.warn("Transient error during Salesforce OAuth token request: HTTP {}", status);
                throw new SalesforceTransientException(
                        "Salesforce OAuth endpoint temporarily unavailable (HTTP " + status + ")", status, ex);
            }
            log.error("Permanent error during Salesforce OAuth token request: HTTP {}", status);
            throw new SalesforcePermanentException(
                    "Salesforce OAuth authentication failed (HTTP " + status + ")", status, ex);
        } catch (ResourceAccessException ex) {
            log.warn("Network/timeout error during Salesforce OAuth token request: {}", ex.getMessage());
            throw new SalesforceTransientException(
                    "Salesforce OAuth request timed out or failed to connect", 0, ex);
        }
    }

    private Duration resolveTtl(Long expiresInSeconds) {
        Duration rawTtl = (expiresInSeconds != null && expiresInSeconds > 0)
                ? Duration.ofSeconds(expiresInSeconds)
                : properties.getTokenTtl();
        if (rawTtl.compareTo(EXPIRY_SAFETY_BUFFER) > 0) {
            return rawTtl.minus(EXPIRY_SAFETY_BUFFER);
        }
        return rawTtl;
    }

    private static String normalizeBaseUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record SalesforceToken(String accessToken, String instanceUrl, Instant expiresAt) {
    }

    public record OAuthTokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("instance_url") String instanceUrl,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") Long expiresIn
    ) {
    }
}

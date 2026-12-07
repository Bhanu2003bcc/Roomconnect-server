package com.roomconnect.shared.config;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.regex.Pattern;

/**
 * Configuration properties for the Salesforce CRM integration.
 * Validation of mandatory credentials and API settings is enforced only when {@code salesforce.enabled=true}.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "salesforce")
public class SalesforceProperties {

    private static final Pattern API_VERSION_PATTERN = Pattern.compile("^v\\d+\\.\\d+$");

    private boolean enabled = false;
    private String loginUrl = "https://login.salesforce.com";
    private String clientId;
    private String clientSecret;
    private String apiVersion = "v62.0";
    private String externalIdField = "RoomConnect_User_ID__c";
    private String leadSource = "Web";
    private String leadStatus = "New";
    private Duration connectTimeout = Duration.ofSeconds(5);
    private Duration readTimeout = Duration.ofSeconds(10);
    private Duration tokenTtl = Duration.ofMinutes(15);

    @PostConstruct
    public void validate() {
        if (!enabled) {
            return;
        }
        requireNonBlank(loginUrl, "salesforce.login-url (SALESFORCE_LOGIN_URL)");
        requireNonBlank(clientId, "salesforce.client-id (SALESFORCE_CLIENT_ID)");
        requireNonBlank(clientSecret, "salesforce.client-secret (SALESFORCE_CLIENT_SECRET)");
        requireNonBlank(apiVersion, "salesforce.api-version (SALESFORCE_API_VERSION)");
        requireNonBlank(externalIdField, "salesforce.external-id-field (SALESFORCE_EXTERNAL_ID_FIELD)");
        requireNonBlank(leadSource, "salesforce.lead-source (SALESFORCE_LEAD_SOURCE)");
        requireNonBlank(leadStatus, "salesforce.lead-status (SALESFORCE_LEAD_STATUS)");

        if (!API_VERSION_PATTERN.matcher(apiVersion.trim()).matches()) {
            throw new IllegalStateException(
                    "Invalid salesforce.api-version '" + apiVersion + "'. Expected format like 'v62.0'.");
        }
    }

    private void requireNonBlank(String value, String propertyName) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Mandatory Salesforce property is missing or blank while salesforce.enabled=true: " + propertyName);
        }
    }
}

package com.roomconnect.shared.config;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Configuration properties for the AI Listing Description & Highlights Generator.
 * Mandatory credentials are validated only when {@code ai.enabled=true}.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "ai")
public class AiProperties {

    private boolean enabled = false;
    private String apiUrl = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
    private String apiKey;
    private String model = "gemini-2.5-flash";
    private Duration connectTimeout = Duration.ofSeconds(5);
    private Duration readTimeout = Duration.ofSeconds(15);
    private int rateLimitPerHour = 20;
    private int maxOutputLength = 1200;

    @PostConstruct
    public void validate() {
        if (!enabled) {
            return;
        }
        requireNonBlank(apiUrl, "ai.api-url (AI_API_URL)");
        requireNonBlank(apiKey, "ai.api-key (AI_API_KEY)");
        requireNonBlank(model, "ai.model (AI_MODEL)");
        if (rateLimitPerHour <= 0) {
            throw new IllegalStateException("ai.rate-limit-per-hour must be positive");
        }
        if (maxOutputLength <= 100) {
            throw new IllegalStateException("ai.max-output-length must be greater than 100");
        }
    }

    private void requireNonBlank(String value, String propertyName) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Mandatory AI property is missing or blank while ai.enabled=true: " + propertyName);
        }
    }
}

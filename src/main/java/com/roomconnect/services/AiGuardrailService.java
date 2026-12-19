package com.roomconnect.services;

import com.roomconnect.shared.config.AiProperties;
import com.roomconnect.shared.exception.AppException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Input and output guardrails for AI-generated listing content.
 * Blocks prompt injection attempts on inputs and strips HTML, URLs, and PII
 * (emails, phone numbers) from generated outputs.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiGuardrailService {

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\n\t]]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");
    private static final Pattern PROMPT_INJECTION_PATTERN = Pattern.compile(
            "(?i)(ignore\\s+(all\\s+)?(previous|prior|above)\\s+instructions"
                    + "|system\\s+prompt"
                    + "|reveal\\s+(your\\s+)?(api|secret|key|prompt|token)"
                    + "|jailbreak"
                    + "|</?\\s*(system|assistant|user|script)\\b"
                    + "|act\\s+as\\s+a\\b)");

    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]*>");
    private static final Pattern URL_PATTERN = Pattern.compile("(?i)(https?://\\S+|www\\.\\S+)");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?:\\+?\\d[\\d\\s-]{8,14}\\d)");

    private final AiProperties aiProperties;

    /**
     * Sanitizes and validates an untrusted text input field before sending it to the LLM.
     */
    public String sanitizeInput(UUID ownerId, String fieldName, String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String cleaned = CONTROL_CHARS.matcher(value).replaceAll("");
        cleaned = MULTI_SPACE.matcher(cleaned).replaceAll(" ").trim();

        if (PROMPT_INJECTION_PATTERN.matcher(cleaned).find()) {
            log.warn("AI_GUARDRAIL_INPUT_BLOCKED ownerId={} field={} reason=prompt_injection", ownerId, fieldName);
            throw new AppException("Input contains disallowed instructions or unsafe content", HttpStatus.BAD_REQUEST);
        }
        if (URL_PATTERN.matcher(cleaned).find() || EMAIL_PATTERN.matcher(cleaned).find()) {
            log.warn("AI_GUARDRAIL_INPUT_BLOCKED ownerId={} field={} reason=external_contact_or_url", ownerId, fieldName);
            throw new AppException("Links and email addresses are not allowed in " + fieldName, HttpStatus.BAD_REQUEST);
        }

        if (cleaned.length() > maxLength) {
            cleaned = cleaned.substring(0, maxLength).trim();
        }
        return cleaned;
    }

    /**
     * Sanitizes and validates LLM output to ensure no HTML, URLs, or PII leak into listings.
     */
    public SanitizedOutput sanitizeOutput(UUID ownerId, String rawDescription, List<String> rawHighlights) {
        String description = sanitizeOutputText(ownerId, "description", rawDescription);
        if (description == null || description.isBlank()) {
            log.warn("AI_GUARDRAIL_OUTPUT_REJECTED ownerId={} reason=empty_description", ownerId);
            throw new AppException("AI generated an empty description. Please try again.", HttpStatus.BAD_GATEWAY);
        }

        List<String> highlights = rawHighlights == null ? List.of() : rawHighlights.stream()
                .map(h -> sanitizeOutputText(ownerId, "highlight", h))
                .filter(h -> h != null && !h.isBlank())
                .limit(5)
                .toList();

        StringBuilder formatted = new StringBuilder(description);
        if (!highlights.isEmpty()) {
            formatted.append("\n\nHighlights:");
            for (String h : highlights) {
                formatted.append("\n• ").append(h);
            }
        }

        int maxLen = aiProperties.getMaxOutputLength();
        String combined = formatted.toString();
        if (combined.length() > maxLen) {
            combined = combined.substring(0, maxLen).trim();
        }

        return new SanitizedOutput(description, highlights, combined);
    }

    private String sanitizeOutputText(UUID ownerId, String field, String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String sanitized = HTML_TAG_PATTERN.matcher(text).replaceAll("");
        boolean redacted = false;

        if (URL_PATTERN.matcher(sanitized).find()) {
            sanitized = URL_PATTERN.matcher(sanitized).replaceAll("[removed]");
            redacted = true;
        }
        if (EMAIL_PATTERN.matcher(sanitized).find()) {
            sanitized = EMAIL_PATTERN.matcher(sanitized).replaceAll("[removed]");
            redacted = true;
        }
        if (PHONE_PATTERN.matcher(sanitized).find()) {
            sanitized = PHONE_PATTERN.matcher(sanitized).replaceAll("[removed]");
            redacted = true;
        }
        if (redacted) {
            log.warn("AI_GUARDRAIL_OUTPUT_REDACTED ownerId={} field={}", ownerId, field);
        }
        return MULTI_SPACE.matcher(sanitized).replaceAll(" ").trim();
    }

    public record SanitizedOutput(String description, List<String> highlights, String formattedDescription) {
    }
}

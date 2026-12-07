package com.roomconnect.shared.exception;

/**
 * Retryable Salesforce integration exception (e.g., network timeouts,
 * rate limiting 429, or temporary 5xx server errors).
 */
public class SalesforceTransientException extends RuntimeException {

    private final int statusCode;

    public SalesforceTransientException(String message, int statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public SalesforceTransientException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }
}

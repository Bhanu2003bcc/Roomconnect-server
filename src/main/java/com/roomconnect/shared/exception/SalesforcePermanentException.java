package com.roomconnect.shared.exception;

/**
 * Non-retryable Salesforce integration exception (e.g., invalid credentials,
 * validation errors, insufficient permissions, or misconfigured API version/field).
 */
public class SalesforcePermanentException extends RuntimeException {

    private final int statusCode;

    public SalesforcePermanentException(String message, int statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public SalesforcePermanentException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }
}

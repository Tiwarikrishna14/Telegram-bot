package com.smartai.telegrambot.exception;

public class TelegramApiException extends RuntimeException {
    private final String operation;
    private final String reason;
    private final Integer statusCode;
    private final Integer retryAfter;

    public TelegramApiException(String message, Integer statusCode, Integer retryAfter) {
        this(message, statusCode, retryAfter, "unknown", "unspecified");
    }

    public TelegramApiException(
            String message,
            Integer statusCode,
            Integer retryAfter,
            String operation,
            String reason) {
        super(message);
        this.operation = operation;
        this.reason = reason;
        this.statusCode = statusCode;
        this.retryAfter = retryAfter;
    }

    public boolean transientFailure() {
        if (statusCode == null)
            return !reason.equals("missing_token")
                    && !reason.equals("interrupted")
                    && !reason.equals("invalid_response");
        return statusCode == 429 || statusCode == 408 || statusCode >= 500 && statusCode < 600;
    }

    public String getOperation() {
        return operation;
    }

    public String getReason() {
        return reason;
    }

    public Integer getStatusCode() {
        return statusCode;
    }

    public Integer getRetryAfter() {
        return retryAfter;
    }
}

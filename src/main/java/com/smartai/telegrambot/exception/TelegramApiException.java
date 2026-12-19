package com.smartai.telegrambot.exception;

public class TelegramApiException extends RuntimeException {
    private final Integer statusCode;
    private final Integer retryAfter;

    public TelegramApiException(String message, Integer statusCode, Integer retryAfter) {
        super(message);
        this.statusCode = statusCode;
        this.retryAfter = retryAfter;
    }

    public Integer getStatusCode() {
        return statusCode;
    }

    public Integer getRetryAfter() {
        return retryAfter;
    }
}

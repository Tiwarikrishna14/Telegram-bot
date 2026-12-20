package com.smartai.telegrambot.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("telegram.bot")
public class TelegramProperties {
    private String token;
    @Positive private Long ownerId;

    private TelegramBotMode mode = TelegramBotMode.POLLING;
    @Valid private Polling polling = new Polling();
    @Valid private Webhook webhook = new Webhook();

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public TelegramBotMode getMode() {
        return mode;
    }

    public void setMode(TelegramBotMode mode) {
        this.mode = mode;
    }

    public Polling getPolling() {
        return polling;
    }

    public void setPolling(Polling polling) {
        this.polling = polling;
    }

    public Webhook getWebhook() {
        return webhook;
    }

    public void setWebhook(Webhook webhook) {
        this.webhook = webhook;
    }

    public static class Polling {
        @Min(1)
        @Max(50)
        private int timeout = 30;

        @Min(1)
        private long fixedDelay = 1000;

        @Min(1)
        @Max(1000)
        private int limit = 1000;

        public int getTimeout() {
            return timeout;
        }

        public void setTimeout(int v) {
            timeout = v;
        }

        public long getFixedDelay() {
            return fixedDelay;
        }

        public void setFixedDelay(long v) {
            fixedDelay = v;
        }

        public int getLimit() {
            return limit;
        }

        public void setLimit(int v) {
            limit = v;
        }
    }

    public static class Webhook {
        private String url;
        private String secretToken;

        public String getUrl() {
            return url;
        }

        public void setUrl(String v) {
            url = v;
        }

        public String getSecretToken() {
            return secretToken;
        }

        public void setSecretToken(String v) {
            secretToken = v;
        }
    }
}

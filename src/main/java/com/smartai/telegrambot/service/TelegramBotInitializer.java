package com.smartai.telegrambot.service;

import com.smartai.telegrambot.config.*;
import com.smartai.telegrambot.dto.TelegramDtos.BotCommand;
import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class TelegramBotInitializer {
    private static final Logger log = LoggerFactory.getLogger(TelegramBotInitializer.class);
    private final TelegramApiService api;
    private final TelegramProperties props;

    public TelegramBotInitializer(TelegramApiService a, TelegramProperties p) {
        api = a;
        props = p;
    }

    @PostConstruct
    void initialize() {
        if (props.getToken() == null || props.getToken().isBlank()) {
            log.warn("Telegram bot token is not configured; Telegram initialization is skipped");
            return;
        }
        var me = api.getMe();
        if (props.getMode() == TelegramBotMode.WEBHOOK) {
            validateWebhook();
            api.setWebhook(props.getWebhook().getUrl(), props.getWebhook().getSecretToken());
        } else api.deleteWebhook();
        api.setMyCommands(
                List.of(
                        new BotCommand("start", "Start AI Assistant"),
                        new BotCommand("menu", "Open main menu"),
                        new BotCommand("help", "Help and support")));
        log.info("Telegram bot @{} initialized in {} mode", me.username(), props.getMode());
    }

    private void validateWebhook() {
        String url = props.getWebhook().getUrl(), secret = props.getWebhook().getSecretToken();
        if (url == null || url.isBlank() || secret == null || secret.length() < 8)
            throw new IllegalStateException(
                    "Webhook mode requires an HTTPS URL and a secret token of at least 8 characters");
        try {
            if (!"https".equalsIgnoreCase(URI.create(url).getScheme()))
                throw new IllegalArgumentException();
        } catch (Exception e) {
            throw new IllegalStateException("Webhook mode requires a valid HTTPS URL");
        }
    }
}

package com.smartai.telegrambot.controller;

import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.dispatcher.TelegramUpdateDispatcher;
import com.smartai.telegrambot.dto.TelegramDtos.Update;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/telegram")
@ConditionalOnProperty(name = "telegram.bot.mode", havingValue = "WEBHOOK")
public class TelegramWebhookController {
    private final TelegramProperties props;
    private final TelegramUpdateDispatcher dispatcher;
    private final Executor executor;

    public TelegramWebhookController(
            TelegramProperties p, TelegramUpdateDispatcher d, Executor telegramWebhookExecutor) {
        props = p;
        dispatcher = d;
        executor = telegramWebhookExecutor;
    }

    @PostMapping("/webhook")
    public ResponseEntity<Void> receive(
            @RequestHeader(value = "X-Telegram-Bot-Api-Secret-Token", required = false)
                    String secret,
            @RequestBody Update update) {
        if (props.getWebhook().getSecretToken() == null
                || !java.security.MessageDigest.isEqual(
                        props.getWebhook()
                                .getSecretToken()
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        (secret == null ? "" : secret)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            executor.execute(() -> dispatcher.dispatch(update));
            return ResponseEntity.ok().build();
        } catch (RejectedExecutionException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }
}

package com.smartai.telegrambot.controller;

import static com.smartai.telegrambot.constants.TelegramConstants.WEBHOOK_SECRET;

import com.smartai.telegrambot.dispatcher.TelegramUpdateDispatcher;
import com.smartai.telegrambot.dto.TelegramDtos.Update;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.persistence.UpdateMode;
import com.smartai.telegrambot.service.BotRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/telegram")
public class TelegramWebhookController {
    private static final Logger log = LoggerFactory.getLogger(TelegramWebhookController.class);
    private final BotRegistry registry;
    private final TelegramUpdateDispatcher dispatcher;
    private final Executor executor;

    public TelegramWebhookController(
            BotRegistry registry,
            TelegramUpdateDispatcher dispatcher,
            @Qualifier("telegramWebhookExecutor") Executor executor) {
        this.registry = registry;
        this.dispatcher = dispatcher;
        this.executor = executor;
    }

    @PostMapping({"/webhook", "/webhook/{botId}"})
    public ResponseEntity<Void> receive(
            @PathVariable(name = "botId", required = false) Long botId,
            @RequestHeader(value = "X-Telegram-Bot-Api-Secret-Token", required = false)
                    String secret,
            @RequestBody Update update) {
        var bot = (botId == null ? registry.legacy() : registry.active(botId)).orElse(null);
        if (bot == null
                || bot.mode() != UpdateMode.WEBHOOK
                || bot.webhookSecret() == null
                || secret == null
                || !WEBHOOK_SECRET.matcher(secret).matches()
                || !MessageDigest.isEqual(
                        bot.webhookSecret().getBytes(StandardCharsets.UTF_8),
                        secret.getBytes(StandardCharsets.UTF_8)))
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            executor.execute(
                    () -> {
                        if (registry.active(bot.id()).orElse(null) != bot) return;
                        try {
                            dispatcher.dispatch(bot, update);
                        } catch (TelegramApiException e) {
                            log.warn(
                                    "Webhook failure bot={} update={} method={} status={} reason={} retryAfterSeconds={}",
                                    bot.telegramBotId(),
                                    update.updateId(),
                                    e.getOperation(),
                                    e.getStatusCode(),
                                    e.getReason(),
                                    e.getRetryAfter());
                        }
                    });
            return ResponseEntity.ok().build();
        } catch (RejectedExecutionException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }
}

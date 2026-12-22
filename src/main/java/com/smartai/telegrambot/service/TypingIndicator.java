package com.smartai.telegrambot.service;

import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.persistence.BotSettingsRepository;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("database")
public class TypingIndicator {
    private static final Logger log = LoggerFactory.getLogger(TypingIndicator.class);
    private static final Executor REFRESH =
            CompletableFuture.delayedExecutor(4, TimeUnit.SECONDS, Thread::startVirtualThread);
    private final BotSettingsRepository settings;
    private final TelegramApiService api;

    public TypingIndicator(BotSettingsRepository settings, TelegramApiService api) {
        this.settings = settings;
        this.api = api;
    }

    public boolean show(BotContext bot, long chatId) {
        if (!settings.existsByBotIdAndShowTypingTrue(bot.id())) return false;
        try {
            api.sendChatAction(bot, chatId, "typing");
            return true;
        } catch (TelegramApiException failure) {
            log.debug(
                    "Typing indicator unavailable for bot {} ({})", bot.id(), failure.getReason());
            return false;
        }
    }

    public void refreshWhile(BotContext bot, long chatId, BooleanSupplier pending) {
        REFRESH.execute(
                () -> {
                    if (pending.getAsBoolean() && show(bot, chatId))
                        refreshWhile(bot, chatId, pending);
                });
    }
}

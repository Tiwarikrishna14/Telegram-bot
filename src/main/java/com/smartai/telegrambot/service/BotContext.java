package com.smartai.telegrambot.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.smartai.telegrambot.persistence.Bot;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.persistence.UpdateMode;

public record BotContext(
        long id,
        long telegramBotId,
        String username,
        BotType type,
        UpdateMode mode,
        @JsonIgnore String token,
        @JsonIgnore String webhookSecret,
        boolean enabled,
        boolean legacy) {
    static BotContext from(Bot bot, boolean enabled, boolean legacy) {
        return new BotContext(
                bot.getId(),
                bot.getTelegramBotId(),
                bot.getUsername(),
                bot.getBotType(),
                bot.getUpdateMode(),
                bot.getToken(),
                bot.getWebhookSecret(),
                enabled,
                legacy);
    }

    BotContext withPolling() {
        return new BotContext(
                id,
                telegramBotId,
                username,
                type,
                UpdateMode.LONG_POLLING,
                token,
                null,
                enabled,
                legacy);
    }

    @Override
    public String toString() {
        return "BotContext[id=" + id + ", username=" + username + ", mode=" + mode + "]";
    }
}

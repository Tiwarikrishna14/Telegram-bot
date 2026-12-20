package com.smartai.telegrambot.dispatcher;

import com.smartai.telegrambot.dto.TelegramDtos.Update;
import com.smartai.telegrambot.handler.TelegramMessageHandler;
import com.smartai.telegrambot.service.BotContext;
import com.smartai.telegrambot.service.BotRegistry;
import com.smartai.telegrambot.service.UpdateDeduplicationService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class TelegramUpdateDispatcher {
    private final TelegramMessageHandler handler;
    private final UpdateDeduplicationService dedup;

    private final ObjectProvider<BotRegistry> registry;

    public TelegramUpdateDispatcher(TelegramMessageHandler h, UpdateDeduplicationService d) {
        this(h, d, null);
    }

    @Autowired
    public TelegramUpdateDispatcher(
            TelegramMessageHandler h,
            UpdateDeduplicationService d,
            ObjectProvider<BotRegistry> registry) {
        this.registry = registry;
        handler = h;
        dedup = d;
    }

    public void dispatch(BotContext bot, Update update) {
        if (!bot.enabled() || update == null) return;
        if (registry != null && registry.getObject().active(bot.id()).orElse(null) != bot) return;
        if (!dedup.firstTime(bot, update.updateId())) return;
        if (update.callbackQuery() != null) handler.callback(bot, update.callbackQuery());
        else if (update.message() != null) handler.handle(bot, update.message());
    }
}

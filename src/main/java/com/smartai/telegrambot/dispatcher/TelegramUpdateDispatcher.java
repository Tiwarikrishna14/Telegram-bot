package com.smartai.telegrambot.dispatcher;

import com.smartai.telegrambot.dto.TelegramDtos.Update;
import com.smartai.telegrambot.handler.TelegramMessageHandler;
import com.smartai.telegrambot.service.UpdateDeduplicationService;
import org.springframework.stereotype.Component;

@Component
public class TelegramUpdateDispatcher {
    private final TelegramMessageHandler handler;
    private final UpdateDeduplicationService dedup;

    public TelegramUpdateDispatcher(TelegramMessageHandler h, UpdateDeduplicationService d) {
        handler = h;
        dedup = d;
    }

    public void dispatch(Update update) {
        if (update == null || !dedup.firstTime(update.updateId())) return;
        if (update.message() != null) handler.handle(update.message());
    }
}

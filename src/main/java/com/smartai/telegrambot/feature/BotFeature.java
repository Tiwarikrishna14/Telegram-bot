package com.smartai.telegrambot.feature;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.service.BotContext;
import java.util.List;
import java.util.Set;

public interface BotFeature {
    record Metadata(
            String code,
            String displayName,
            String description,
            List<BotCommand> commands,
            Set<String> menuActions,
            boolean enabledByDefault) {
        public Metadata {
            commands = List.copyOf(commands);
            menuActions = Set.copyOf(menuActions);
        }
    }

    record Request(
            BotContext bot,
            Message message,
            CallbackQuery callback,
            boolean continuation,
            boolean showKeyboard,
            List<String> menuActions) {}

    Metadata metadata();

    void execute(Request request);
}

package com.smartai.telegrambot.handler;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.BotFeature;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import java.util.List;
import java.util.Set;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(2)
public class CommandHandler implements BotFeature {
    private static final Metadata HELP =
            new Metadata(
                    "help",
                    "Help",
                    "Explain how to use the menu",
                    List.of(new BotCommand("help", "Help and support")),
                    Set.of("Help"),
                    true);
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;

    public CommandHandler(TelegramApiService api, TelegramKeyboardService keyboard) {
        this.api = api;
        this.keyboard = keyboard;
    }

    public Metadata metadata() {
        return HELP;
    }

    public void execute(Request request) {
        api.sendMessage(
                request.bot(),
                new SendMessageRequest(
                        request.message().chat().id(),
                        "Choose an available action below. Use Back or Cancel to leave a conversation.",
                        keyboard.replyKeyboard(request)));
    }
}

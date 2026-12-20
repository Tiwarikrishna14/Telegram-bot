package com.smartai.telegrambot.handler;

import com.smartai.telegrambot.constants.TelegramConstants;
import com.smartai.telegrambot.dto.TelegramDtos.BotCommand;
import com.smartai.telegrambot.dto.TelegramDtos.SendMessageRequest;
import com.smartai.telegrambot.feature.BotFeature;
import com.smartai.telegrambot.persistence.BotSettings;
import com.smartai.telegrambot.persistence.BotSettingsRepository;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(1)
public class MenuHandler implements BotFeature {
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;
    private final Metadata metadata;
    private final Optional<BotSettingsRepository> settings;

    public MenuHandler(
            TelegramApiService api,
            TelegramKeyboardService keyboard,
            Optional<BotSettingsRepository> settings) {
        this.settings = settings;
        this.api = api;
        this.keyboard = keyboard;
        metadata =
                new Metadata(
                        "welcome",
                        "Main menu",
                        "Welcome and show the main keyboard",
                        List.of(
                                new BotCommand("start", "Start bot"),
                                new BotCommand("menu", "Open main menu"),
                                new BotCommand("back", "Back to main menu"),
                                new BotCommand("cancel", "Cancel current action")),
                        Set.of("Main Menu"),
                        true);
    }

    public Metadata metadata() {
        return metadata;
    }

    public void execute(Request request) {
        String reply =
                settings.flatMap(repo -> repo.findById(request.bot().id()))
                        .map(BotSettings::getWelcomeMessage)
                        .orElse(TelegramConstants.WELCOME);
        api.sendMessage(
                request.bot(),
                new SendMessageRequest(
                        request.message().chat().id(), reply, keyboard.replyKeyboard(request)));
    }
}

package com.smartai.telegrambot.handler;

import com.smartai.telegrambot.dto.TelegramDtos.Message;
import com.smartai.telegrambot.dto.TelegramDtos.SendMessageRequest;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import org.springframework.stereotype.Component;

@Component
public class TelegramMessageHandler {
    private final CommandHandler commands;
    private final MenuHandler menu;
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;

    public TelegramMessageHandler(
            CommandHandler c, MenuHandler m, TelegramApiService a, TelegramKeyboardService k) {
        commands = c;
        menu = m;
        api = a;
        keyboard = k;
    }

    public void handle(Message message) {
        if (message.chat() == null || message.chat().id() == null) return;
        Long id = message.chat().id();
        if (!"private".equalsIgnoreCase(message.chat().type())) {
            api.sendMessage(
                    new SendMessageRequest(
                            id, "This bot currently supports private chats only.", null));
            return;
        }
        if (message.text() == null || message.text().isBlank()) {
            api.sendMessage(
                    new SendMessageRequest(
                            id, "Please send text or use the menu.", keyboard.mainKeyboard()));
            return;
        }
        if (commands.handle(id, message.text())) return;
        if (menu.handle(id, message.text())) return;
        api.sendMessage(
                new SendMessageRequest(
                        id,
                        "I don't recognize that yet. Use /menu to choose a service.",
                        keyboard.mainKeyboard()));
    }
}

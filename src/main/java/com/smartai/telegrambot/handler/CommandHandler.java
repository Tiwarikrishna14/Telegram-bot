package com.smartai.telegrambot.handler;

import com.smartai.telegrambot.constants.TelegramConstants;
import com.smartai.telegrambot.dto.TelegramDtos.SendMessageRequest;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import org.springframework.stereotype.Component;

@Component
public class CommandHandler {
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;

    public CommandHandler(TelegramApiService api, TelegramKeyboardService keyboard) {
        this.api = api;
        this.keyboard = keyboard;
    }

    public boolean handle(Long chatId, String text) {
        if ("/start".equalsIgnoreCase(text) || "/menu".equalsIgnoreCase(text)) {
            welcome(chatId);
            return true;
        }
        if ("/help".equalsIgnoreCase(text)) {
            api.sendMessage(
                    new SendMessageRequest(
                            chatId,
                            "Use the menu to choose a service. AI features are coming soon.",
                            keyboard.mainKeyboard()));
            return true;
        }
        return text != null && text.startsWith("/") ? unknown(chatId) : false;
    }

    private boolean unknown(Long id) {
        api.sendMessage(
                new SendMessageRequest(id, "Unknown command. Try /menu.", keyboard.mainKeyboard()));
        return true;
    }

    public void welcome(Long id) {
        api.sendMessage(
                new SendMessageRequest(id, TelegramConstants.WELCOME, keyboard.mainKeyboard()));
    }
}

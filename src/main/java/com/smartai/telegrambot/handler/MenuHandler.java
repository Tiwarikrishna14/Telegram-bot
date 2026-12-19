package com.smartai.telegrambot.handler;

import com.smartai.telegrambot.dto.TelegramDtos.SendMessageRequest;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class MenuHandler {
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;
    private final CommandHandler commands;
    private final Map<String, String> responses =
            Map.of(
                    " Ask AI",
                    "Ask AI is being prepared. Send a question and AI integration can be connected here.",
                    " Coding Assistant",
                    "Coding Assistant is ready for future code-help integration.",
                    " Resume Builder",
                    "Resume Builder will help structure your resume soon.",
                    " Interview Preparation",
                    "Interview Preparation will provide practice questions soon.",
                    "⭐ Premium",
                    "Premium plans are not available yet.",
                    " My Usage",
                    "Usage tracking is not available yet.",
                    "⚙️ Settings",
                    "Settings are not available yet.");

    public MenuHandler(
            TelegramApiService api, TelegramKeyboardService keyboard, CommandHandler commands) {
        this.api = api;
        this.keyboard = keyboard;
        this.commands = commands;
    }

    public boolean handle(Long chatId, String text) {
        if (" Main Menu".equals(text)) {
            commands.welcome(chatId);
            return true;
        }
        String reply = responses.get(text);
        if (reply == null) return false;
        api.sendMessage(new SendMessageRequest(chatId, reply, keyboard.mainKeyboard()));
        return true;
    }
}

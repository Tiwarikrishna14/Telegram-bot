package com.smartai.telegrambot.service;

import java.util.List;

import org.springframework.stereotype.Service;

import com.smartai.telegrambot.dto.TelegramDtos.ReplyKeyboard;

@Service
public class TelegramKeyboardService {
    public ReplyKeyboard mainKeyboard() {
        return new ReplyKeyboard(
                List.of(
                        List.of(" Ask AI", " Coding Assistant"),
                        List.of(" Resume Builder", " Interview Preparation"),
                        List.of("⭐ Premium", " My Usage"),
                        List.of("⚙️ Settings", " Main Menu")),
                true,
                false,
                true,
                "Select an option or ask anything");
    }
}

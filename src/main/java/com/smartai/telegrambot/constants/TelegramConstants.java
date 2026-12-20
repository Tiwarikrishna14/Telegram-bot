package com.smartai.telegrambot.constants;

import java.util.regex.Pattern;

public final class TelegramConstants {
    private TelegramConstants() {}

    public static final Pattern BOT_TOKEN = Pattern.compile("[0-9]{1,20}:[A-Za-z0-9_-]{20,128}");
    public static final Pattern WEBHOOK_SECRET = Pattern.compile("[A-Za-z0-9_-]{8,256}");

    public static final String WELCOME =
            "Welcome to Smart AI Assistant!\n\nYour personal AI-powered assistant.\n\nPlease select a service from the menu below.";
}

package com.smartai.telegrambot.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public class WebhookConfirmationRequired extends RuntimeException {
    private final String fingerprint;

    WebhookConfirmationRequired(String fingerprint) {
        super("Webhook takeover requires explicit confirmation");
        this.fingerprint = fingerprint;
    }

    public String fingerprint() {
        return fingerprint;
    }

    static void check(
            BotContext bot,
            String current,
            String target,
            String confirmation,
            boolean registration) {
        if (current.isEmpty() || (!registration && current.equals(target))) return;
        String value = bot.telegramBotId() + "\n" + bot.mode() + "\n" + target + "\n" + current;
        try {
            String fingerprint =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(value.getBytes(StandardCharsets.UTF_8)));
            if (!fingerprint.equals(confirmation))
                throw new WebhookConfirmationRequired(fingerprint);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

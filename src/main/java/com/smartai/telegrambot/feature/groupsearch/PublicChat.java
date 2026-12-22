package com.smartai.telegrambot.feature.groupsearch;

import java.time.Instant;

public record PublicChat(
        long chatId,
        Long supergroupId,
        String title,
        String username,
        String publicLink,
        String description,
        Type type,
        Integer memberCount,
        Boolean verified,
        Boolean scam,
        Boolean fake,
        Instant retrievedAt) {
    boolean flagged() {
        return Boolean.TRUE.equals(scam) || Boolean.TRUE.equals(fake);
    }

    public enum Type {
        GROUP,
        CHANNEL
    }
}

package com.smartai.telegrambot.persistence;

import com.smartai.telegrambot.feature.groupsearch.PublicChat;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "telegram_public_chats")
public class TelegramPublicChat {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private long telegramChatId;
    private Long telegramSupergroupId;
    private String title;
    private String username;
    private String description;

    @Enumerated(EnumType.STRING)
    private PublicChat.Type chatType;

    private Integer memberCount;
    private Boolean verified;
    private Boolean scam;
    private Boolean fake;
    private String availabilityStatus;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant lastSyncedAt;

    protected TelegramPublicChat() {}

    public PublicChat toPublicChat() {
        return new PublicChat(
                telegramChatId,
                telegramSupergroupId,
                title,
                username,
                username == null || !"AVAILABLE".equals(availabilityStatus)
                        ? null
                        : "https://t.me/" + username,
                description,
                chatType,
                memberCount,
                verified,
                scam,
                fake,
                lastSyncedAt);
    }
}

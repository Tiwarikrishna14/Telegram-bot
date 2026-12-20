package com.smartai.telegrambot.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

@Entity
@Table(name = "bot_users")
public class BotUser {
    @EmbeddedId private BotUserId id;

    private Long activeConversationId;
    private String language;

    public Long getActiveConversationId() {
        return activeConversationId;
    }

    public void setActiveConversationId(Long id) {
        this.activeConversationId = id;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected BotUser() {}

    public BotUser(BotUserId id) {
        this.id = id;
    }

    public BotUserId getId() {
        return id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

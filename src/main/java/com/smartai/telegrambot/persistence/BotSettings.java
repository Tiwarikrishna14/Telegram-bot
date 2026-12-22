package com.smartai.telegrambot.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "bot_settings")
public class BotSettings {
    @Id private Long botId;

    private String welcomeMessage;

    private String language;

    private String branding;
    private boolean showTyping;

    @JdbcTypeCode(SqlTypes.JSON)
    private JsonNode keyboardPreferences;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected BotSettings() {}

    public BotSettings(
            Long botId,
            String welcomeMessage,
            String language,
            String branding,
            JsonNode keyboardPreferences) {
        this.botId = botId;
        this.welcomeMessage = welcomeMessage;
        this.language = language;
        this.branding = branding;
        this.keyboardPreferences = keyboardPreferences;
    }

    public Long getBotId() {
        return botId;
    }

    public String getWelcomeMessage() {
        return welcomeMessage;
    }

    public void setWelcomeMessage(String welcomeMessage) {
        this.welcomeMessage = welcomeMessage;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getBranding() {
        return branding;
    }

    public void setBranding(String branding) {
        this.branding = branding;
    }

    public boolean isShowTyping() {
        return showTyping;
    }

    public void setShowTyping(boolean showTyping) {
        this.showTyping = showTyping;
    }

    public boolean oneTimeKeyboard() {
        return keyboardPreferences != null && keyboardPreferences.path("oneTime").asBoolean();
    }

    public JsonNode getKeyboardPreferences() {
        return keyboardPreferences;
    }

    public void setKeyboardPreferences(JsonNode keyboardPreferences) {
        this.keyboardPreferences = keyboardPreferences;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

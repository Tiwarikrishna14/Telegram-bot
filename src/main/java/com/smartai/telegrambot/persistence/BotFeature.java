package com.smartai.telegrambot.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

@Entity
@Table(name = "bot_features")
public class BotFeature {
    @EmbeddedId private BotFeatureId id;

    private boolean enabled;
    private boolean showKeyboard = true;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected BotFeature() {}

    public BotFeature(BotFeatureId id, boolean enabled) {
        this.id = id;
        this.enabled = enabled;
    }

    public BotFeatureId getId() {
        return id;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isShowKeyboard() {
        return showKeyboard;
    }

    public void setShowKeyboard(boolean value) {
        showKeyboard = value;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

package com.smartai.telegrambot.persistence;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.smartai.telegrambot.dto.TelegramDtos.BotCommand;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.List;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

@Entity
@Table(name = "bots")
public class Bot {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version private long revision;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private BotOwner owner;

    private long telegramBotId;

    private String username;

    private String displayName;
    private String description;
    private String shortDescription;

    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private List<BotCommand> commands;

    @Column(name = "encrypted_token")
    @JsonIgnore
    @Convert(converter = SecretConverter.class)
    private String token;

    @Enumerated(EnumType.STRING)
    private BotType botType;

    @Enumerated(EnumType.STRING)
    private Status status;

    @Enumerated(EnumType.STRING)
    private UpdateMode updateMode;

    @JsonIgnore
    @Convert(converter = SecretConverter.class)
    private String webhookSecret;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected Bot() {}

    public Bot(
            BotOwner owner,
            long telegramBotId,
            String username,
            String displayName,
            String token,
            BotType botType,
            Status status,
            UpdateMode updateMode,
            String webhookSecret) {
        this.owner = owner;
        this.telegramBotId = telegramBotId;
        this.username = username;
        this.displayName = displayName;
        this.token = token;
        this.botType = botType;
        this.status = status;
        this.updateMode = updateMode;
        this.webhookSecret = webhookSecret;
    }

    public void retryRegistration(
            String username, String displayName, String token, UpdateMode mode, String secret) {
        this.username = username;
        this.displayName = displayName;
        this.token = token;
        this.updateMode = mode;
        this.webhookSecret = secret;
        this.status = Status.PENDING;
    }

    public long getRevision() {
        return revision;
    }

    public Long getId() {
        return id;
    }

    public BotOwner getOwner() {
        return owner;
    }

    public long getTelegramBotId() {
        return telegramBotId;
    }

    public String getUsername() {
        return username;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String value) {
        description = value;
    }

    public void setCommands(List<BotCommand> values) {
        commands = values;
    }

    public List<BotCommand> getCommands() {
        return commands;
    }

    public void rotateToken(String value) {
        token = value;
    }

    public void changeMode(UpdateMode mode, String secret) {
        updateMode = mode;
        webhookSecret = secret;
    }

    public String getShortDescription() {
        return shortDescription;
    }

    public void setShortDescription(String value) {
        shortDescription = value;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getToken() {
        return token;
    }

    public BotType getBotType() {
        return botType;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    public UpdateMode getUpdateMode() {
        return updateMode;
    }

    public String getWebhookSecret() {
        return webhookSecret;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

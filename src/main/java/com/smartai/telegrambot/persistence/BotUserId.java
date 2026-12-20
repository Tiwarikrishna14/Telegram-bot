package com.smartai.telegrambot.persistence;

import jakarta.persistence.Embeddable;
import java.io.Serializable;

@Embeddable
public record BotUserId(long botId, long telegramUserId) implements Serializable {}

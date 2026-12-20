package com.smartai.telegrambot.persistence;

import jakarta.persistence.Embeddable;
import java.io.Serializable;

@Embeddable
public record BotFeatureId(long botId, long featureId) implements Serializable {}

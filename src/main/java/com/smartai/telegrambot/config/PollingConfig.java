package com.smartai.telegrambot.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "telegram.bot.mode", havingValue = "POLLING", matchIfMissing = true)
public class PollingConfig {}

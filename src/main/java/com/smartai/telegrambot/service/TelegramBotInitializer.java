package com.smartai.telegrambot.service;

import static com.smartai.telegrambot.constants.TelegramConstants.WEBHOOK_SECRET;

import com.smartai.telegrambot.config.TelegramBotMode;
import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.persistence.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class TelegramBotInitializer {
    private static final Logger log = LoggerFactory.getLogger(TelegramBotInitializer.class);
    private final TelegramApiService api;
    private final TelegramProperties props;
    private final BotRegistry registry;
    private final Optional<BotRepository> bots;
    private final Optional<BotOwnerRepository> owners;

    public TelegramBotInitializer(
            TelegramApiService api,
            TelegramProperties props,
            BotRegistry registry,
            Optional<BotRepository> bots,
            Optional<BotOwnerRepository> owners) {
        this.api = api;
        this.props = props;
        this.registry = registry;
        this.bots = bots;
        this.owners = owners;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void refresh() {
        synchronized (registry) {
            refreshRegistry();
        }
    }

    private void refreshRegistry() {
        var contexts = new LinkedHashMap<Long, BotContext>();
        var verified = configuredBot();
        var legacy = verified;
        if (legacy != null && bots.isPresent() && props.getOwnerId() != null)
            persistIfMissing(legacy);
        for (var bot : bots.map(BotRepository::findAll).orElseGet(List::of)) {
            boolean configured = legacy != null && legacy.telegramBotId() == bot.getTelegramBotId();
            if (configured && bot.getBotType() != BotType.MASTER) {
                log.error(
                        "Configured master identity belongs to managed bot {}. Keeping its registered transport.",
                        bot.getId());
                legacy = null;
                configured = false;
            }
            boolean enabled =
                    bot.getStatus() == Status.ACTIVE && bot.getOwner().getStatus() == Status.ACTIVE;
            if (configured
                    && enabled
                    && Objects.equals(props.getOwnerId(), bot.getOwner().getTelegramUserId())) {
                boolean missingSecret =
                        bot.getUpdateMode() == UpdateMode.WEBHOOK && bot.getWebhookSecret() == null;
                if (missingSecret && !validSecret(legacy.webhookSecret())) {
                    log.error("Master bot {} needs a webhook secret", bot.getId());
                    legacy = null;
                    continue;
                }
                if (missingSecret || !bot.getToken().equals(legacy.token())) {
                    if (missingSecret) bot.changeMode(UpdateMode.WEBHOOK, legacy.webhookSecret());
                    bot.rotateToken(legacy.token());
                    bots.orElseThrow().save(bot);
                    log.info("Updated verified master credentials for bot {}", bot.getId());
                }
            }
            contexts.put(bot.getId(), BotContext.from(bot, enabled, configured));
            if (configured) legacy = null;
        }
        if (legacy != null) contexts.put(legacy.id(), legacy);
        registry.retain(contexts.keySet());
        for (var bot : contexts.values()) {
            try {
                registry.register(bot, verified);
            } catch (TelegramApiException e) {
                log.error(
                        "Bot {} inactive during {} status={} reason={} retryAfterSeconds={}",
                        bot.id(),
                        e.getOperation(),
                        e.getStatusCode(),
                        e.getReason(),
                        e.getRetryAfter());
            } catch (IllegalArgumentException | WebhookConfirmationRequired e) {
                log.error(
                        "Bot {} is inactive after configuration failure ({})",
                        bot.id(),
                        e.getClass().getSimpleName());
            }
        }
    }

    private BotContext configuredBot() {
        String token = props.getToken();
        if (token == null || token.isBlank()) return null;
        try {
            var me = api.getMe(token);
            if (me == null
                    || me.id() == null
                    || me.id() <= 0
                    || me.username() == null
                    || me.username().isBlank())
                throw new TelegramApiException("Missing bot identity", null, null);
            var mode =
                    props.getMode() == TelegramBotMode.WEBHOOK
                            ? UpdateMode.WEBHOOK
                            : UpdateMode.LONG_POLLING;
            return new BotContext(
                    -me.id(),
                    me.id(),
                    me.username(),
                    BotType.MASTER,
                    mode,
                    token,
                    mode == UpdateMode.WEBHOOK ? props.getWebhook().getSecretToken() : null,
                    true,
                    true);
        } catch (TelegramApiException e) {
            log.error(
                    "Could not identify the configured Telegram bot (status {})",
                    e.getStatusCode());
            return null;
        }
    }

    private static boolean validSecret(String secret) {
        return secret != null && WEBHOOK_SECRET.matcher(secret).matches();
    }

    private void persistIfMissing(BotContext bot) {
        if (bot.mode() == UpdateMode.WEBHOOK && !validSecret(bot.webhookSecret())) return;
        var repository = bots.orElseThrow();
        if (repository.findByTelegramBotId(bot.telegramBotId()).isPresent()) return;
        var ownerRepository = owners.orElseThrow();
        long ownerId = props.getOwnerId();
        var owner =
                ownerRepository
                        .findByTelegramUserId(ownerId)
                        .orElseGet(
                                () -> ownerRepository.save(new BotOwner(ownerId, Status.ACTIVE)));
        repository.save(
                new Bot(
                        owner,
                        bot.telegramBotId(),
                        bot.username(),
                        bot.username(),
                        bot.token(),
                        BotType.MASTER,
                        Status.ACTIVE,
                        bot.mode(),
                        bot.webhookSecret()));
    }
}

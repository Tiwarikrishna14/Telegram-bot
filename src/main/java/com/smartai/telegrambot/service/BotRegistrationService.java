package com.smartai.telegrambot.service;

import static com.smartai.telegrambot.constants.TelegramConstants.BOT_TOKEN;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.smartai.telegrambot.dto.TelegramDtos.BotUser;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.persistence.*;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("database")
public class BotRegistrationService {
    public record Request(
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String token,
            UpdateMode updateMode,
            Long sourceBotId,
            String confirmWebhookTakeover) {
        @Override
        public String toString() {
            return "Bot registration request";
        }
    }

    public record Result(
            long botId,
            long telegramBotId,
            String username,
            String displayName,
            UpdateMode updateMode,
            Status status) {}

    public static class Conflict extends RuntimeException {}

    private final BotRepository bots;
    private final BotOwnerRepository owners;
    private final BotSettingsRepository settings;
    private final BotFeatureService features;
    private final TelegramApiService api;
    private final BotRegistry registry;
    private final TransactionTemplate transactions;
    private static final SecureRandom random = new SecureRandom();

    public BotRegistrationService(
            BotRepository bots,
            BotOwnerRepository owners,
            BotSettingsRepository settings,
            BotFeatureService features,
            TelegramApiService api,
            BotRegistry registry,
            TransactionTemplate transactions) {
        this.bots = bots;
        this.owners = owners;
        this.settings = settings;
        this.features = features;
        this.api = api;
        this.registry = registry;
        this.transactions = transactions;
    }

    static boolean validToken(String token) {
        return token != null && BOT_TOKEN.matcher(token).matches();
    }

    @Transactional(propagation = Propagation.NEVER)
    public Result register(long actor, Request request) {
        if (request.updateMode() == null || !validToken(request.token()))
            throw new IllegalArgumentException("Invalid bot credentials or mode");
        var owner =
                owners.findByTelegramUserId(actor)
                        .filter(o -> o.getStatus() == Status.ACTIVE)
                        .orElseThrow(SecurityException::new);
        var me = api.getMe(request.token());
        if (me == null
                || me.id() == null
                || me.id() <= 0
                || me.username() == null
                || me.username().isBlank()
                || me.displayName() == null
                || me.displayName().isBlank())
            throw new TelegramApiException("Missing bot identity", null, null);
        Long switchRevision = confirmPollingSwitch(owner, me, request);
        var bot = transactions.execute(tx -> reserve(actor, request, me, switchRevision));
        if (bot.getStatus() == Status.PENDING) {
            var context = BotContext.from(bot, true, false);
            try {
                registry.registerPending(
                        context,
                        request.confirmWebhookTakeover(),
                        () -> finish(bot, Status.ACTIVE));
            } catch (RuntimeException failure) {
                finish(bot, Status.FAILED);
                throw failure;
            }
        }
        return new Result(
                bot.getId(),
                me.id(),
                bot.getUsername(),
                bot.getDisplayName(),
                bot.getUpdateMode(),
                Status.ACTIVE);
    }

    // Leave an active webhook untouched until the owner confirms the switch.
    private Long confirmPollingSwitch(BotOwner owner, BotUser me, Request request) {
        if (request.updateMode() != UpdateMode.LONG_POLLING || request.sourceBotId() != null)
            return null;
        var existing = bots.findByTelegramBotId(me.id()).orElse(null);
        if (existing == null
                || existing.getStatus() != Status.ACTIVE
                || existing.getUpdateMode() != UpdateMode.WEBHOOK
                || existing.getBotType() != BotType.MANAGED
                || !existing.getOwner().getId().equals(owner.getId())
                || !existing.getToken().equals(request.token())) return null;
        registry.checkWebhook(
                BotContext.from(existing, true, false).withPolling(),
                null,
                request.confirmWebhookTakeover(),
                true);
        return existing.getRevision();
    }

    private Bot reserve(long actor, Request request, BotUser me, Long switchRevision) {
        var owner = owners.findByTelegramUserId(actor).orElseThrow(SecurityException::new);
        if (owner.getStatus() != Status.ACTIVE) throw new SecurityException();
        if (registry.legacy().filter(b -> b.telegramBotId() == me.id()).isPresent())
            throw new Conflict();
        bots.expireRegistration(me.id(), Instant.now().minusSeconds(600));
        var bot = bots.findByTelegramBotId(me.id()).orElse(null);
        boolean initialize = bot == null;
        String secret = request.updateMode() == UpdateMode.WEBHOOK ? newSecret() : null;
        if (bot != null) {
            if (!bot.getOwner().getId().equals(owner.getId())
                    || bot.getBotType() != BotType.MANAGED
                    || bot.getStatus() == Status.STOPPED
                    || bot.getStatus() == Status.DISABLED
                    || bot.getStatus() == Status.PENDING) throw new Conflict();
            if (bot.getStatus() == Status.ACTIVE) {
                if (!bot.getToken().equals(request.token())) throw new Conflict();
                if (bot.getUpdateMode() != request.updateMode()) {
                    if (!Objects.equals(switchRevision, bot.getRevision())) throw new Conflict();
                } else if (registry.active(bot.getId()).isPresent()) return bot;
            }
            if (bot.getWebhookSecret() != null && request.updateMode() == UpdateMode.WEBHOOK)
                secret = bot.getWebhookSecret();
            bot.retryRegistration(
                    me.username(), me.displayName(), request.token(), request.updateMode(), secret);
        } else {
            bot =
                    bots.save(
                            new Bot(
                                    owner,
                                    me.id(),
                                    me.username(),
                                    me.displayName(),
                                    request.token(),
                                    BotType.MANAGED,
                                    Status.PENDING,
                                    request.updateMode(),
                                    secret));
        }
        if (settings.findById(bot.getId()).isEmpty())
            settings.save(new BotSettings(bot.getId(), null, null, null, null));
        if (initialize) features.initializeRegistration(actor, bot, request.sourceBotId());
        return bot;
    }

    private void finish(Bot attempt, Status status) {
        transactions.executeWithoutResult(
                tx -> {
                    var current = bots.findById(attempt.getId()).orElseThrow();
                    if (current.getRevision() != attempt.getRevision()
                            || current.getStatus() != Status.PENDING) throw new Conflict();
                    if (status == Status.ACTIVE && current.getOwner().getStatus() != Status.ACTIVE)
                        throw new SecurityException();
                    current.setStatus(status);
                });
    }

    static String newSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}

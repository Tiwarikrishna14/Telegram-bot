package com.smartai.telegrambot.service;

import static com.smartai.telegrambot.constants.TelegramConstants.WEBHOOK_SECRET;

import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.feature.FeatureRegistry;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.persistence.Status;
import com.smartai.telegrambot.persistence.UpdateMode;
import com.smartai.telegrambot.receiver.TelegramPollingReceiver;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class BotRegistry {
    private final TelegramApiService api;
    private final TelegramPollingReceiver polling;
    private final TelegramProperties properties;
    private final Map<Long, BotContext> registered = new ConcurrentHashMap<>();
    private final Map<Long, BotContext> active = new ConcurrentHashMap<>();
    private final Map<Long, Thread> workers = new HashMap<>();
    private final FeatureRegistry features;
    private boolean closed;

    public BotRegistry(
            TelegramApiService api,
            TelegramPollingReceiver polling,
            TelegramProperties properties,
            FeatureRegistry features) {
        this.features = features;
        this.api = api;
        this.polling = polling;
        this.properties = properties;
    }

    public Optional<BotContext> find(long id) {
        return Optional.ofNullable(registered.get(id));
    }

    public Optional<BotContext> active(long id) {
        return Optional.ofNullable(active.get(id));
    }

    public Optional<BotContext> legacy() {
        return active.values().stream().filter(BotContext::legacy).findFirst();
    }

    synchronized void refreshCommands(long botId) {
        var bot = active.get(botId);
        if (bot == null || bot.type() != BotType.MANAGED) return;
        try {
            api.setMyCommands(bot, features.commands(botId, Status.ACTIVE));
        } catch (RuntimeException failure) {
            throw new BotEditService.SyncFailed(failure);
        }
    }

    public void register(BotContext bot) {
        register(bot, null);
    }

    synchronized void register(BotContext bot, BotContext verified) {
        register(bot, verified, null, null);
    }

    synchronized void registerPending(BotContext bot, String confirmation, Runnable commit) {
        register(bot, bot, confirmation, commit);
    }

    void validateTransport(BotContext bot, String confirmation) {
        String url = bot.mode() == UpdateMode.WEBHOOK ? webhookUrl(bot) : null;
        if (bot.enabled()) checkWebhook(bot, url, confirmation, false);
    }

    synchronized void restart(BotContext bot) {
        stop(bot.id());
        register(bot);
    }

    synchronized void reconfigure(BotContext verified, String confirmation) {
        stop(verified.id());
        register(verified, verified, confirmation, null);
    }

    private void register(
            BotContext bot, BotContext verified, String confirmation, Runnable commit) {
        boolean pending = commit != null;
        if (closed) throw new IllegalStateException("Bot registry is closed");
        if (!pending && bot.equals(active.get(bot.id()))) return;
        for (var other : registered.values()) {
            if (other.id() == bot.id() && other.telegramBotId() != bot.telegramBotId())
                throw new IllegalArgumentException("Bot ID cannot be reassigned");
            if (other.id() != bot.id()
                    && (other.telegramBotId() == bot.telegramBotId()
                            || (other.legacy() && bot.legacy())))
                throw new IllegalArgumentException("Duplicate bot identity");
        }
        stop(bot.id());
        if (!pending) registered.put(bot.id(), bot);
        if (!bot.enabled()) return;

        if (verified == null
                || verified.telegramBotId() != bot.telegramBotId()
                || !verified.token().equals(bot.token())) {
            var me = api.getMe(bot.token());
            if (me == null || !Objects.equals(me.id(), bot.telegramBotId()))
                throw new IllegalArgumentException("Telegram credentials do not match bot ID");
        }
        String url = bot.mode() == UpdateMode.WEBHOOK ? webhookUrl(bot) : null;
        var commands =
                pending ? features.commands(bot.id(), Status.PENDING) : features.initialize(bot);
        boolean hasWebhook = checkWebhook(bot, url, confirmation, pending);
        if (url != null) api.setWebhook(bot, url);
        else if (hasWebhook) api.deleteWebhook(bot);
        api.setMyCommands(bot, commands);

        if (pending) {
            commit.run();
            registered.put(bot.id(), bot);
        }
        if (bot.mode() == UpdateMode.LONG_POLLING) {
            var worker =
                    Thread.ofVirtual()
                            .name("telegram-poll-" + bot.id())
                            .unstarted(
                                    () -> {
                                        try {
                                            polling.poll(bot, () -> active.get(bot.id()) == bot);
                                        } finally {
                                            active.computeIfPresent(
                                                    bot.id(),
                                                    (id, current) ->
                                                            current == bot ? null : current);
                                        }
                                    });
            workers.put(bot.id(), worker);
            active.put(bot.id(), bot);
            worker.start();
        } else active.put(bot.id(), bot);
    }

    boolean checkWebhook(BotContext bot, String url, String confirmation, boolean pending) {
        var info = api.getWebhookInfo(bot);
        if (info == null || info.url() == null)
            throw new TelegramApiException("Cannot determine webhook status", null, null);
        WebhookConfirmationRequired.check(bot, info.url(), url, confirmation, pending);
        return !info.url().isEmpty();
    }

    private String webhookUrl(BotContext bot) {
        String url = properties.getWebhook().getUrl();
        URI endpoint;
        try {
            endpoint = URI.create(Objects.requireNonNullElse(url, ""));
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException("Invalid webhook URL");
        }
        if (!"https".equals(endpoint.getScheme())
                || endpoint.getHost() == null
                || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null
                || endpoint.getUserInfo() != null
                || bot.webhookSecret() == null
                || !WEBHOOK_SECRET.matcher(bot.webhookSecret()).matches())
            throw new IllegalArgumentException(
                    "A public HTTPS webhook URL and valid secret are required");
        return bot.legacy() ? url : url.replaceFirst("/+$", "") + "/" + bot.id();
    }

    synchronized void retain(Set<Long> ids) {
        for (long id : List.copyOf(registered.keySet())) {
            if (!ids.contains(id)) {
                stop(id);
                registered.remove(id);
            }
        }
    }

    synchronized void unregister(long id) {
        var bot = registered.get(id);
        stop(id);
        if (bot != null && bot.enabled() && bot.mode() == UpdateMode.WEBHOOK) {
            var current = api.getWebhookInfo(bot);
            if (current != null && webhookUrl(bot).equals(current.url())) api.deleteWebhook(bot);
        }
        registered.remove(id);
    }

    private void stop(long id) {
        active.remove(id);
        Thread worker = workers.get(id);
        if (worker == null) return;
        worker.interrupt();
        try {
            if (!worker.join(Duration.ofSeconds(3)))
                throw new IllegalStateException("Polling worker still stopping");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted stopping bot " + id, e);
        }
        workers.remove(id);
    }

    @PreDestroy
    public synchronized void close() {
        closed = true;
        active.clear();
        workers.values().forEach(Thread::interrupt);
        registered.clear();
        long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        for (var worker : workers.values()) {
            try {
                if (!worker.join(Duration.ofNanos(Math.max(0, until - System.nanoTime()))))
                    org.slf4j.LoggerFactory.getLogger(BotRegistry.class)
                            .warn("Polling worker did not finish during shutdown");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        workers.clear();
    }
}

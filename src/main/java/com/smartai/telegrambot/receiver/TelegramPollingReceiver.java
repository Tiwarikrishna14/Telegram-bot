package com.smartai.telegrambot.receiver;

import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.dispatcher.TelegramUpdateDispatcher;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.service.BotContext;
import com.smartai.telegrambot.service.TelegramApiService;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class TelegramPollingReceiver {
    private static final Logger log = LoggerFactory.getLogger(TelegramPollingReceiver.class);
    private final TelegramApiService api;
    private final TelegramUpdateDispatcher dispatcher;
    private final TelegramProperties.Polling polling;
    private final Map<Long, Long> offsets = new ConcurrentHashMap<>();

    public TelegramPollingReceiver(
            TelegramApiService api, TelegramUpdateDispatcher dispatcher, TelegramProperties props) {
        this.api = api;
        this.dispatcher = dispatcher;
        polling = props.getPolling();
    }

    public void poll(BotContext bot, BooleanSupplier running) {
        int failures = 0;
        long id = bot.telegramBotId();
        try {
            while (running.getAsBoolean()) {
                long delay = polling.getFixedDelay();
                String phase = "fetch";
                long start = System.nanoTime();
                try {
                    var updates =
                            api.getUpdates(
                                    bot,
                                    offsets.getOrDefault(id, 0L),
                                    polling.getTimeout(),
                                    Math.min(100, polling.getLimit()));
                    phase = "dispatch";
                    for (var update : updates) {
                        if (!running.getAsBoolean()) return;
                        dispatcher.dispatch(bot, update);
                        if (update.updateId() != null)
                            offsets.merge(id, update.updateId() + 1, Math::max);
                    }
                    if (failures > 0)
                        log.info("Telegram polling recovered for bot {}", bot.telegramBotId());
                    failures = 0;
                } catch (RuntimeException e) {
                    if (!running.getAsBoolean()) return;
                    if (phase.equals("fetch")) {
                        failures++;
                        if (failures >= 3
                                || (e instanceof TelegramApiException apiFailure
                                        && !apiFailure.transientFailure())) {
                            log.error(
                                    "Stopped polling bot={} failures={} status={} reason={}",
                                    id,
                                    failures,
                                    e instanceof TelegramApiException error
                                            ? error.getStatusCode()
                                            : null,
                                    e instanceof TelegramApiException error
                                            ? error.getReason()
                                            : e.getClass().getSimpleName());
                            return;
                        }
                    }
                    Integer retry =
                            e instanceof TelegramApiException error ? error.getRetryAfter() : null;
                    delay =
                            Math.max(
                                    delay,
                                    retry == null
                                            ? Math.min(60000L, 1000L << failures)
                                            : retry * 1000L);
                    if (e instanceof TelegramApiException error) {
                        log.warn(
                                "Telegram failure bot={} phase={} method={} status={} reason={} elapsedMs={} retryMs={}",
                                id,
                                phase,
                                error.getOperation(),
                                error.getStatusCode(),
                                error.getReason(),
                                (System.nanoTime() - start) / 1_000_000,
                                delay);
                    } else {
                        log.warn(
                                "Telegram failure bot={} phase={} error={} retryMs={}",
                                id,
                                phase,
                                e.getClass().getSimpleName(),
                                delay);
                    }
                }
                if (running.getAsBoolean()) Thread.sleep(delay);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

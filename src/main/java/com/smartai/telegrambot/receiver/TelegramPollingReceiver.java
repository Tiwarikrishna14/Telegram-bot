package com.smartai.telegrambot.receiver;

import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.dispatcher.TelegramUpdateDispatcher;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.service.TelegramApiService;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.atomic.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "telegram.bot.mode", havingValue = "POLLING", matchIfMissing = true)
public class TelegramPollingReceiver {
    private final TelegramApiService api;
    private final TelegramProperties props;
    private final TelegramUpdateDispatcher dispatcher;
    private final AtomicBoolean polling = new AtomicBoolean();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicLong offset = new AtomicLong();
    private int failures;
    private long retryAt;

    public TelegramPollingReceiver(
            TelegramApiService a, TelegramProperties p, TelegramUpdateDispatcher d) {
        api = a;
        props = p;
        dispatcher = d;
    }

    @Scheduled(fixedDelayString = "${telegram.bot.polling.fixed-delay:1000}")
    public void poll() {
        if (stopping.get()
                || System.currentTimeMillis() < retryAt
                || !polling.compareAndSet(false, true)) return;
        try {
            var updates =
                    api.getUpdates(
                            offset.get(),
                            props.getPolling().getTimeout(),
                            props.getPolling().getLimit());
            for (var u : updates) {
                if (stopping.get()) break;
                dispatcher.dispatch(u);
                if (u.updateId() != null) offset.accumulateAndGet(u.updateId() + 1, Math::max);
            }
            failures = 0;
            retryAt = 0;
        } catch (TelegramApiException e) {
            failures = Math.min(failures + 1, 8);
            long delay =
                    e.getRetryAfter() != null
                            ? e.getRetryAfter() * 1000L
                            : Math.min(60_000L, 1000L * (1L << failures));
            retryAt = System.currentTimeMillis() + delay;
        } finally {
            polling.set(false);
        }
    }

    @PreDestroy
    public void stop() {
        stopping.set(true);
    }
}

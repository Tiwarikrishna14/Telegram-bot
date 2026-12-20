package com.smartai.telegrambot.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class UpdateDeduplicationService {
    private record Key(long telegramBotId, long updateId) {}

    private static final int MAX = 10_000;
    private final Map<Key, Boolean> seen =
            new LinkedHashMap<>(MAX, .75f, true) {
                protected boolean removeEldestEntry(Map.Entry<Key, Boolean> e) {
                    return size() > MAX;
                }
            };

    private final Optional<JdbcClient> database;

    public UpdateDeduplicationService() {
        this(Optional.empty());
    }

    @Autowired
    public UpdateDeduplicationService(Optional<JdbcClient> database) {
        this.database = database;
    }

    public boolean firstTime(BotContext bot, Long id) {
        if (id == null) return true;
        if (bot.id() > 0 && database.isPresent()) {
            return database.get()
                            .sql(
                                    "insert into bot_updates(bot_id,update_id) values (?,?) on conflict do nothing")
                            .param(bot.id())
                            .param(id)
                            .update()
                    == 1;
        }
        synchronized (seen) {
            return seen.putIfAbsent(new Key(bot.telegramBotId(), id), Boolean.TRUE) == null;
        }
    }
}

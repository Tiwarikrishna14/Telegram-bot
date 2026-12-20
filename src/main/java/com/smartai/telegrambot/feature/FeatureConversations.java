package com.smartai.telegrambot.feature;

import java.util.LinkedHashMap;
import org.springframework.stereotype.Component;

@Component
public class FeatureConversations {
    private record Conversation(long botId, long chatId, long userId) {}

    private final LinkedHashMap<Conversation, String> pending = new LinkedHashMap<>();

    public synchronized void awaitReply(long botId, long chatId, long userId, String code) {
        pending.put(new Conversation(botId, chatId, userId), code);
        if (pending.size() > 10_000) pending.pollFirstEntry();
    }

    public synchronized boolean awaitingReply(long botId, long chatId, long userId) {
        return pending.containsKey(new Conversation(botId, chatId, userId));
    }

    public synchronized String takeReply(long botId, long chatId, long userId) {
        return pending.remove(new Conversation(botId, chatId, userId));
    }
}

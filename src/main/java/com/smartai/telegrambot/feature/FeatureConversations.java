package com.smartai.telegrambot.feature;

import java.util.LinkedHashMap;
import org.springframework.stereotype.Component;

@Component
public class FeatureConversations {
    // Consume a stale reply once so private search terms cannot fall through to chat history.
    private static final String INVALIDATED = "";

    private record Conversation(long botId, long chatId, long userId) {}

    private final LinkedHashMap<Conversation, String> pending = new LinkedHashMap<>();

    public synchronized void awaitReply(long botId, long chatId, long userId, String code) {
        pending.put(new Conversation(botId, chatId, userId), code);
        if (pending.size() > 10_000) pending.pollFirstEntry();
    }

    public synchronized boolean awaitingReply(long botId, long chatId, long userId) {
        String code = pending.get(new Conversation(botId, chatId, userId));
        return code != null && !INVALIDATED.equals(code);
    }

    public synchronized String takeReply(long botId, long chatId, long userId) {
        return pending.remove(new Conversation(botId, chatId, userId));
    }

    public synchronized void invalidateFeature(long botId, String code) {
        pending.replaceAll(
                (owner, value) ->
                        owner.botId() == botId && value.equals(code) ? INVALIDATED : value);
    }

    public synchronized void clear(long botId, long chatId, long userId) {
        pending.remove(new Conversation(botId, chatId, userId));
    }
}

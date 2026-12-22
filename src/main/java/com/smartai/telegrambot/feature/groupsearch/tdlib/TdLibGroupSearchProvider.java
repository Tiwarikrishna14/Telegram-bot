package com.smartai.telegrambot.feature.groupsearch.tdlib;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider;
import com.smartai.telegrambot.feature.groupsearch.PublicChat;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TdLibGroupSearchProvider implements GroupSearchProvider {
    private static final int BATCH_SIZE = 4;
    private static final int SEARCH_TIMEOUT_SECONDS = 30;

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{1,32}");
    private final TdLibClient client;
    private final int limit;

    public TdLibGroupSearchProvider(
            TdLibClient client, @Value("${telegram.group-search.result-limit:10}") int limit) {
        this.client = client;
        this.limit = limit;
    }

    @Override
    public CompletionStage<Results> search(Query request) {
        String query = request.keywords();
        Scope scope = request.scope();
        if (!client.isReady() || limit < 1 || limit > 100)
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Group search provider unavailable"));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SEARCH_TIMEOUT_SECONDS);
        return client.execute(method("searchPublicChats").put("query", query))
                .thenCompose(
                        response -> {
                            if (!response.path("chat_ids").isArray())
                                throw new IllegalStateException("Missing TDLib chat IDs");
                            var ids = new LinkedHashSet<Long>();
                            for (var id : response.path("chat_ids")) {
                                if (id.isIntegralNumber()
                                        && id.canConvertToLong()
                                        && id.asLong() != 0) ids.add(id.asLong());
                            }
                            return fetchBatch(ids.iterator(), scope, new ArrayList<>(), deadline);
                        })
                .orTimeout(SEARCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private CompletableFuture<Results> fetchBatch(
            Iterator<Long> ids, Scope scope, List<PublicChat> results, long deadline) {
        if (System.nanoTime() - deadline >= 0)
            return CompletableFuture.failedFuture(new TimeoutException());
        int size = Math.min(BATCH_SIZE, limit - results.size());
        var batch = new ArrayList<CompletableFuture<PublicChat>>(size);
        while (ids.hasNext() && batch.size() < size) {
            batch.add(lookup(ids.next(), scope));
        }
        if (batch.isEmpty()) return CompletableFuture.completedFuture(new Results(results));
        return CompletableFuture.allOf(batch.toArray(CompletableFuture[]::new))
                .thenCompose(
                        done -> {
                            // Keep Telegram order even when lookups finish out of order.
                            for (var lookup : batch) {
                                var chat = lookup.join();
                                if (chat != null) results.add(chat);
                            }
                            return fetchBatch(ids, scope, results, deadline);
                        });
    }

    private CompletableFuture<PublicChat> lookup(long chatId, Scope scope) {
        return client.execute(method("getChat").put("chat_id", chatId))
                .thenCompose(
                        chat -> {
                            var type = chat.path("type");
                            long groupId = type.path("supergroup_id").asLong();
                            if (chat.path("id").asLong() != chatId
                                    || !"chatTypeSupergroup".equals(type.path("@type").asText())
                                    || groupId <= 0
                                    || !type.path("is_channel").isBoolean())
                                return CompletableFuture.completedFuture(null);
                            boolean channel = type.path("is_channel").asBoolean();
                            if ((channel && scope == Scope.GROUPS)
                                    || (!channel && scope == Scope.CHANNELS))
                                return CompletableFuture.completedFuture(null);
                            return client.execute(
                                            method("getSupergroup").put("supergroup_id", groupId))
                                    .thenCompose(group -> enrich(chat, group, groupId, channel));
                        })
                .exceptionally(
                        error -> {
                            Throwable cause =
                                    error instanceof CompletionException ? error.getCause() : error;
                            if (cause instanceof TelegramApiException api
                                    && api.getStatusCode() != null
                                    && Set.of(400, 403, 404).contains(api.getStatusCode()))
                                return null;
                            throw new CompletionException(cause);
                        });
    }

    private CompletableFuture<PublicChat> enrich(
            JsonNode chat, JsonNode group, long groupId, boolean channel) {
        String username = group.path("usernames").path("active_usernames").path(0).textValue();
        if (group.path("id").asLong() != groupId
                || username == null
                || !USERNAME.matcher(username).matches()
                || group.path("is_direct_messages_group").asBoolean()
                || group.path("is_channel").asBoolean(channel) != channel
                || "chatMemberStatusBanned".equals(group.path("status").path("@type").asText())
                || !group.path("restriction_info").path("restriction_reason").asText("").isBlank())
            return CompletableFuture.completedFuture(null);

        return client.execute(method("getSupergroupFullInfo").put("supergroup_id", groupId))
                .exceptionally(
                        error -> {
                            if (error instanceof TimeoutException
                                    || error instanceof TelegramApiException api
                                            && api.transientFailure()
                                            && !Objects.equals(api.getStatusCode(), 429))
                                return JsonNodeFactory.instance.missingNode();
                            throw new CompletionException(error);
                        })
                .thenApply(
                        info -> {
                            int count = info.path("member_count").asInt();
                            if (count <= 0) count = group.path("member_count").asInt();
                            var status = group.path("verification_status");
                            return new PublicChat(
                                    chat.path("id").asLong(),
                                    groupId,
                                    text(chat, "title"),
                                    username,
                                    "https://t.me/" + username,
                                    text(info, "description"),
                                    channel ? PublicChat.Type.CHANNEL : PublicChat.Type.GROUP,
                                    count > 0 ? count : null,
                                    flag(status, "is_verified"),
                                    flag(status, "is_scam"),
                                    flag(status, "is_fake"),
                                    Instant.now());
                        });
    }

    private static ObjectNode method(String type) {
        return JsonNodeFactory.instance.objectNode().put("@type", type);
    }

    private static String text(JsonNode node, String key) {
        String value = node.path(key).textValue();
        return value == null || value.isBlank() ? null : value;
    }

    private static Boolean flag(JsonNode node, String key) {
        return node.path(key).isBoolean() ? node.path(key).booleanValue() : null;
    }
}

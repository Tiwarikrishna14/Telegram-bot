package com.smartai.telegrambot.feature.groupsearch;

import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.*;
import com.smartai.telegrambot.persistence.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("database")
public class GroupSearchService {
    public enum Source {
        TELEGRAM,
        CACHE
    }

    public record Response(Source source, Results results) {}

    private record Key(long botId, Query query) {}

    private final GroupSearchProvider provider;
    private final GroupSearchQueryRepository queries;
    private final GroupSearchResultRepository results;
    private final TelegramPublicChatRepository chats;
    private final TransactionTemplate transactions;
    private final Executor executor;
    private final int limit;
    private final Duration ttl;
    private final SecretKeySpec fingerprintKey;
    private final ConcurrentMap<Key, CompletableFuture<Response>> inFlight =
            new ConcurrentHashMap<>();

    public GroupSearchService(
            GroupSearchProvider provider,
            GroupSearchQueryRepository queries,
            GroupSearchResultRepository results,
            TelegramPublicChatRepository chats,
            TransactionTemplate transactions,
            @Qualifier("groupSearchExecutor") Executor executor,
            @Value("${telegram.group-search.result-limit:10}") int limit,
            @Value("${telegram.group-search.cache-ttl:15m}") Duration ttl,
            @Value("${bot.encryption.key}") String key) {
        this.provider = provider;
        this.queries = queries;
        this.results = results;
        this.chats = chats;
        this.transactions = transactions;
        this.executor = executor;
        this.limit = limit;
        this.ttl = ttl;
        this.fingerprintKey = new SecretKeySpec(Base64.getDecoder().decode(key), "HmacSHA256");
    }

    public CompletionStage<Response> search(long botId, String keywords, Scope scope) {
        if (botId <= 0) throw new IllegalArgumentException("Managed bot required");
        var key = new Key(botId, new Query(keywords, scope));
        if (ttl.compareTo(Duration.ofSeconds(1)) < 0
                || ttl.compareTo(Duration.ofDays(1)) > 0
                || limit < 1
                || limit > 100)
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Invalid search cache configuration"));
        var pending =
                inFlight.computeIfAbsent(
                        key,
                        k ->
                                CompletableFuture.supplyAsync(() -> load(k), executor)
                                        .thenCompose(stage -> stage));
        return pending.whenComplete((response, error) -> inFlight.remove(key, pending))
                .minimalCompletionStage();
    }

    private CompletionStage<Response> load(Key key) {
        byte[] digest = fingerprint(key);
        var hit = transactions.execute(status -> cached(key, digest));
        if (hit.isPresent()) return CompletableFuture.completedFuture(hit.get());
        return provider.search(key.query())
                .thenApplyAsync(
                        found -> transactions.execute(status -> store(key, digest, found)),
                        executor);
    }

    private Optional<Response> cached(Key key, byte[] digest) {
        return queries.findValid(key.botId(), digest, key.query().scope().name(), limit)
                .map(id -> response(key.botId(), id, Source.CACHE));
    }

    private Response store(Key key, byte[] digest, Results found) {
        long botId = key.botId();
        // Serialize only the short cache replacement and eviction transaction for this bot.
        queries.lockBot(botId)
                .orElseThrow(() -> new IllegalStateException("Bot no longer available"));
        var winner = cached(key, digest);
        if (winner.isPresent()) return winner.get();

        queries.makeRoom(botId);
        Instant now = Instant.now();
        long queryId =
                queries.save(
                                new GroupSearchQuery(
                                        botId,
                                        digest,
                                        key.query().scope(),
                                        limit,
                                        now,
                                        now.plus(ttl)))
                        .getId();
        var ordered = new LinkedHashMap<Long, PublicChat>();
        for (var chat : found.chats()) {
            ordered.putIfAbsent(chat.chatId(), chat);
            if (ordered.size() == limit) break;
        }
        // Different bots can encounter the same rows in reverse discovery order.
        ordered.values().stream()
                .sorted(Comparator.comparingLong(PublicChat::chatId))
                .forEach(chats::upsert);
        int position = 0;
        for (long chatId : ordered.keySet()) results.append(queryId, chatId, position++);
        return response(botId, queryId, Source.TELEGRAM);
    }

    private Response response(long botId, long queryId, Source source) {
        return new Response(
                source,
                new Results(
                        results.available(botId, queryId).stream()
                                .map(TelegramPublicChat::toPublicChat)
                                .toList()));
    }

    private byte[] fingerprint(Key key) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(fingerprintKey);
            String value = "group-search:v1:" + key.botId() + ":" + key.query().keywords();
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Could not compute search cache key", failure);
        }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void cleanup() {
        transactions.executeWithoutResult(
                status -> {
                    queries.deleteExpired();
                    chats.deleteUnreferenced();
                });
    }
}

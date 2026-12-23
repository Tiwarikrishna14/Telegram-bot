package com.smartai.telegrambot.feature.groupsearch;

import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Results;
import java.time.Instant;
import java.time.InstantSource;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("database")
class SearchSessions {
    record Owner(long botId, long chatId, long userId) {}

    record View(
            Results results,
            SearchFilters filters,
            int page,
            int pageSize,
            Page<PublicChat> favourites) {

        Page<PublicChat> visible() {
            if (favourites != null) return favourites;
            var filtered = filters.apply(results);
            return new PageImpl<>(
                    filtered.page(page, pageSize),
                    PageRequest.of(page, pageSize),
                    filtered.chats().size());
        }
    }

    private record Entry(String token, Instant expires, View view) {}

    private final LinkedHashMap<Owner, Entry> entries = new LinkedHashMap<>();
    private final InstantSource clock;

    SearchSessions() {
        this(InstantSource.system());
    }

    SearchSessions(InstantSource clock) {
        this.clock = clock;
    }

    synchronized String put(Owner owner, View view) {
        String token = UUID.randomUUID().toString().replace("-", "");
        entries.putLast(owner, new Entry(token, clock.instant().plusSeconds(900), view));
        if (entries.size() > 2000) entries.pollFirstEntry();
        return token;
    }

    synchronized boolean current(Owner owner, String token) {
        var entry = entries.get(owner);
        return entry != null
                && entry.token().equals(token)
                && clock.instant().isBefore(entry.expires());
    }

    synchronized View get(Owner owner, String token) {
        return current(owner, token) ? entries.get(owner).view() : null;
    }

    synchronized void clearBot(long botId) {
        entries.keySet().removeIf(owner -> owner.botId() == botId);
    }

    synchronized void clear(Owner owner) {
        entries.remove(owner);
    }

    @Scheduled(fixedDelay = 60000)
    synchronized void expire() {
        var now = clock.instant();
        entries.values().removeIf(entry -> !now.isBefore(entry.expires()));
    }
}

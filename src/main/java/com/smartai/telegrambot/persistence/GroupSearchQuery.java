package com.smartai.telegrambot.persistence;

import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "group_search_queries")
public class GroupSearchQuery {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private long botId;
    private byte[] normalizedQuery;

    @Enumerated(EnumType.STRING)
    private Scope searchType;

    private int resultLimit;
    private Instant createdAt;
    private Instant expiresAt;

    protected GroupSearchQuery() {}

    public GroupSearchQuery(
            long botId,
            byte[] normalizedQuery,
            Scope scope,
            int limit,
            Instant createdAt,
            Instant expiresAt) {
        this.botId = botId;
        this.normalizedQuery = normalizedQuery;
        this.searchType = scope;
        this.resultLimit = limit;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public Long getId() {
        return id;
    }
}

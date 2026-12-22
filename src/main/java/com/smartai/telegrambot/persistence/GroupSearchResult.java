package com.smartai.telegrambot.persistence;

import jakarta.persistence.*;
import java.io.Serializable;

@Entity
@Table(name = "group_search_results")
public class GroupSearchResult {
    @Embeddable
    public record Key(long queryId, long publicChatId) implements Serializable {}

    @EmbeddedId private Key id;
    private int resultPosition;

    protected GroupSearchResult() {}
}

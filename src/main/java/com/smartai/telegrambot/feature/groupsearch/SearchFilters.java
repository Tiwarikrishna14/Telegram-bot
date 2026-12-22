package com.smartai.telegrambot.feature.groupsearch;

import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Results;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope;
import java.util.Comparator;

record SearchFilters(Scope scope, int minimum, Order order, boolean hideFlagged) {
    enum Order {
        RELEVANCE,
        MEMBERS,
        NAME
    }

    static final SearchFilters DEFAULT = new SearchFilters(Scope.ALL, 0, Order.RELEVANCE, true);

    Results apply(Results results) {
        var matches =
                results.chats().stream()
                        .filter(
                                chat ->
                                        switch (scope) {
                                            case ALL -> true;
                                            case GROUPS -> chat.type() == PublicChat.Type.GROUP;
                                            case CHANNELS -> chat.type() == PublicChat.Type.CHANNEL;
                                        })
                        .filter(
                                chat ->
                                        minimum == 0
                                                || chat.memberCount() != null
                                                        && chat.memberCount() >= minimum)
                        .filter(chat -> !hideFlagged || !chat.flagged());
        return new Results(
                switch (order) {
                    case RELEVANCE -> matches.toList();
                    case MEMBERS ->
                            matches.sorted(
                                            Comparator.comparing(
                                                    PublicChat::memberCount,
                                                    Comparator.nullsLast(
                                                            Comparator.reverseOrder())))
                                    .toList();
                    case NAME ->
                            matches.sorted(
                                            Comparator.comparing(
                                                    PublicChat::title,
                                                    Comparator.nullsLast(
                                                            String.CASE_INSENSITIVE_ORDER)))
                                    .toList();
                });
    }

    SearchFilters change(String action) {
        return switch (action) {
            case "scope" ->
                    new SearchFilters(
                            switch (scope) {
                                case ALL -> Scope.GROUPS;
                                case GROUPS -> Scope.CHANNELS;
                                case CHANNELS -> Scope.ALL;
                            },
                            minimum,
                            order,
                            hideFlagged);
            case "min" ->
                    new SearchFilters(
                            scope,
                            switch (minimum) {
                                case 0 -> 100;
                                case 100 -> 1000;
                                case 1000 -> 10000;
                                default -> 0;
                            },
                            order,
                            hideFlagged);
            case "sort" ->
                    new SearchFilters(
                            scope,
                            minimum,
                            switch (order) {
                                case RELEVANCE -> Order.MEMBERS;
                                case MEMBERS -> Order.NAME;
                                case NAME -> Order.RELEVANCE;
                            },
                            hideFlagged);
            case "flags" -> new SearchFilters(scope, minimum, order, !hideFlagged);
            default -> throw new IllegalArgumentException("Unknown filter");
        };
    }
}

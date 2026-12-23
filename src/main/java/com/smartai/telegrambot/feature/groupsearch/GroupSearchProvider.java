package com.smartai.telegrambot.feature.groupsearch;

import java.text.Normalizer;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.regex.Pattern;

public interface GroupSearchProvider {
    enum Scope {
        GROUPS,
        CHANNELS,
        ALL
    }

    record Query(String keywords, Scope scope) {
        private static final Pattern WHITESPACE = Pattern.compile("(?U)\\s+");

        public Query {
            if (keywords == null || scope == null)
                throw new IllegalArgumentException("Keywords and scope required");
            keywords =
                    WHITESPACE
                            .matcher(Normalizer.normalize(keywords, Normalizer.Form.NFC))
                            .replaceAll(" ")
                            .strip();
            if (keywords.isEmpty()
                    || keywords.codePointCount(0, keywords.length()) > 128
                    || keywords.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Expected 1 to 128 search characters");
        }

        @Override
        public String toString() {
            return "Query[scope=" + scope + "]";
        }
    }

    default CompletionStage<Results> search(String keywords, Scope scope) {
        return search(new Query(keywords, scope));
    }

    CompletionStage<Results> search(Query query);

    record Results(List<PublicChat> chats) {
        public Results {
            chats = List.copyOf(chats);
        }

        public List<PublicChat> page(int pageIndex, int pageSize) {
            if (pageIndex < 0 || pageSize < 1) throw new IllegalArgumentException("Invalid page");
            long offset = (long) pageIndex * pageSize;
            if (offset >= chats.size()) return List.of();
            return chats.subList((int) offset, (int) Math.min(offset + pageSize, chats.size()));
        }
    }
}

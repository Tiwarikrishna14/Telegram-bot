package com.smartai.telegrambot.feature.groupsearch;

import static com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope.*;
import static com.smartai.telegrambot.feature.groupsearch.SearchFilters.Order.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.BotFeature.Request;
import com.smartai.telegrambot.feature.FeatureConversations;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Results;
import com.smartai.telegrambot.feature.groupsearch.SearchSessions.*;
import com.smartai.telegrambot.persistence.BotFeatureRepository;
import com.smartai.telegrambot.persistence.BotUserRepository;
import com.smartai.telegrambot.persistence.GroupSearchFavouriteRepository;
import com.smartai.telegrambot.persistence.TelegramPublicChat;
import com.smartai.telegrambot.service.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class GroupSearchHandlerTest {
    private final TelegramApiService api =
            mock(
                    TelegramApiService.class,
                    withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private final GroupSearchService search =
            mock(
                    GroupSearchService.class,
                    withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private final FeatureConversations conversations = new FeatureConversations();
    private final GroupSearchFavouriteRepository favourites =
            mock(
                    GroupSearchFavouriteRepository.class,
                    withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private final BotUserRepository users =
            mock(
                    BotUserRepository.class,
                    withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private Instant now = Instant.EPOCH;
    private final SearchSessions sessions = new SearchSessions(() -> now);
    private final GroupSearchHandler handler =
            new GroupSearchHandler(
                    api,
                    new TelegramKeyboardService(Optional.empty(), conversations),
                    conversations,
                    search,
                    sessions,
                    favourites,
                    users,
                    mock(BotFeatureRepository.class),
                    mock(TypingIndicator.class));
    private final BotContext bot =
            new BotContext(1, 2, "test", null, null, null, null, true, false);
    private final User actor = new User(5L, "Test");
    private final Message message =
            new Message(1L, new Chat(5L, "private", null), actor, "private query");
    private SendMessageRequest last;

    private PublicChat chat(long id, String title, Integer count) {
        return new PublicChat(
                id,
                null,
                title,
                "chat" + id,
                "https://t.me/chat" + id,
                null,
                id % 2 == 0 ? PublicChat.Type.CHANNEL : PublicChat.Type.GROUP,
                count,
                null,
                id == 7 ? true : null,
                id == 8 ? true : null,
                Instant.EPOCH);
    }

    @Test
    void combinesScopeThresholdAndFlagsAndUsesStableLocalOrdering() {
        var a = chat(1, "Zulu", 100);
        var b = chat(2, "beta", null);
        var c = chat(3, "Alpha", 99);
        var d = chat(4, null, 100);
        var results = new Results(List.of(a, b, c, d, chat(7, "Scam", 500), chat(8, "Fake", 500)));
        assertThat(SearchFilters.DEFAULT.apply(results).chats()).containsExactly(a, b, c, d);
        assertThat(new SearchFilters(GROUPS, 100, RELEVANCE, true).apply(results).chats())
                .containsExactly(a);
        assertThat(new SearchFilters(CHANNELS, 100, MEMBERS, true).apply(results).chats())
                .containsExactly(d);
        assertThat(new SearchFilters(ALL, 0, MEMBERS, true).apply(results).chats())
                .containsExactly(a, d, c, b);
        assertThat(new SearchFilters(ALL, 0, NAME, true).apply(results).chats())
                .containsExactly(c, b, a, d);
        assertThat(new SearchFilters(ALL, 0, RELEVANCE, false).apply(results)).isEqualTo(results);
    }

    private void start() {
        doAnswer(
                        call -> {
                            last = call.getArgument(1);
                            return null;
                        })
                .when(api)
                .sendMessage(eq(bot), any());
        var results =
                new Results(
                        LongStream.rangeClosed(1, 6)
                                .mapToObj(i -> chat(i, "Title " + i, 100))
                                .toList());
        when(search.search(1, "private query", ALL))
                .thenReturn(
                        CompletableFuture.completedFuture(
                                new GroupSearchService.Response(
                                        GroupSearchService.Source.CACHE, results)));
        handler.execute(new Request(bot, message, null, true, true, List.of()));
    }

    private InlineButton button(String name) {
        return ((InlineKeyboard) last.replyMarkup())
                .rows().stream()
                        .flatMap(Collection::stream)
                        .filter(b -> name.equals(b.text()))
                        .findFirst()
                        .orElseThrow();
    }

    private void click(String data) {
        handler.execute(
                new Request(
                        bot,
                        message,
                        new CallbackQuery("id", actor, message, data),
                        false,
                        true,
                        List.of()));
    }

    @Test
    void navigatesOnlyAvailablePagesAndRejectsStaleOrMalformedButtons() {
        start();
        assertThat(last.text()).contains("Page 1/2").doesNotContain("Title 6");
        String next = button("Next").data();
        assertThat(next).doesNotContain("private query").hasSizeLessThanOrEqualTo(64);
        for (String invalid :
                List.of(
                        "bad",
                        next + ":extra",
                        next.replace("next", "prev"),
                        next.replace("next", "remove0"),
                        next.replace("next", "unknown"))) {
            click(invalid);
            assertThat(last.text()).contains("Invalid");
        }
        click(next);
        assertThat(last.text()).contains("Page 2/2", "Title 6");
        String previous = button("Previous").data();
        click(previous.replace("prev", "next"));
        assertThat(last.text()).contains("Invalid");
        click(previous.replace("prev", "save4"));
        assertThat(last.text()).contains("Invalid");
        click(next);
        assertThat(last.text()).contains("Invalid");
        click(previous);
        assertThat(last.text()).contains("Page 1/2");
        click(button("Min: Any").data());
        assertThat(last.text()).contains("Unknown member counts excluded");
        click(button("New search").data());
        assertThat(conversations.awaitingReply(1, 5, 5)).isTrue();
        verifyNoInteractions(favourites);
        verify(search).search(1, "private query", ALL);
    }

    @Test
    void rejectsDifferentActorBotChatAndExpiredTokens() {
        start();
        var save = button("Save 1").data();
        var token = save.split(":")[2];
        assertThat(sessions.get(new Owner(2, 5, 5), token)).isNull();
        assertThat(sessions.get(new Owner(1, 6, 5), token)).isNull();
        handler.execute(
                new Request(
                        bot,
                        message,
                        new CallbackQuery("id", new User(6L, null), message, save),
                        false,
                        true,
                        List.of()));
        assertThat(last.text()).contains("Invalid");
        now = Instant.EPOCH.plusSeconds(900);
        click(save);
        assertThat(last.text()).contains("expired");
        verifyNoInteractions(favourites, users);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void cancelledOrDisabledSearchCannotReplaceNewerScreen(boolean disable) {
        var pending = new CompletableFuture<GroupSearchService.Response>();
        when(search.search(1, "private query", ALL)).thenReturn(pending);
        var request = new Request(bot, message, null, true, true, List.of());
        handler.execute(request);
        if (disable) handler.onDisabled(bot.id());
        else handler.cancel(request);
        pending.complete(
                new GroupSearchService.Response(
                        GroupSearchService.Source.CACHE, new Results(List.of())));
        verifyNoInteractions(api);
    }

    @Test
    void evictsOldestViewWhenCapacityIsReached() {
        var view = new View(new Results(List.of()), SearchFilters.DEFAULT, 0, 5, null);
        var first = new Owner(1, 5, 5);
        var token = sessions.put(first, view);
        for (int i = 6; i < 2006; i++) sessions.put(new Owner(1, i, i), view);
        assertThat(sessions.get(first, token)).isNull();
    }

    @Test
    void savesOpensRemovesAndReturnsToOriginalResultsPage() {
        start();
        click(button("Next").data());
        when(favourites.saveChat(1, 5, 6)).thenReturn(1);
        click(button("Save 1").data());
        verify(users).register(1, 5);
        assertThat(last.text()).contains("Saved to favourites");
        var row =
                mock(
                        TelegramPublicChat.class,
                        withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        when(row.toPublicChat()).thenReturn(chat(6, "Title 6", 100));
        when(favourites.saved(1, 5, PageRequest.of(0, 5)))
                .thenReturn(new PageImpl<>(List.of(row)))
                .thenReturn(new PageImpl<>(List.of()));
        click(button("Favourites").data());
        assertThat(button("Open 1").url()).isEqualTo("https://t.me/chat6");
        click(button("Remove 1").data());
        verify(favourites).removeChat(1, 5, 6);
        assertThat(last.text()).contains("No saved chats");
        click(button("Back").data());
        assertThat(last.text()).contains("Page 2/2", "Title 6");
    }
}

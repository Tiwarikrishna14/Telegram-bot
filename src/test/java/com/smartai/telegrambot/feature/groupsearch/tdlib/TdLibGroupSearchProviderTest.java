package com.smartai.telegrambot.feature.groupsearch.tdlib;

import static com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider;
import com.smartai.telegrambot.feature.groupsearch.PublicChat;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TdLibGroupSearchProviderTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final TdLibClient client =
            mock(TdLibClient.class, withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private final GroupSearchProvider provider = new TdLibGroupSearchProvider(client, 10);

    private ObjectNode method(String name) {
        return mapper.createObjectNode().put("@type", name);
    }

    private ObjectNode searchRequest() {
        return method("searchPublicChats").put("query", "Café Java");
    }

    private void discover(long... ids) {
        when(client.isReady()).thenReturn(true);
        var chats = method("chats");
        var array = chats.putArray("chat_ids");
        for (long id : ids) array.add(id);
        when(client.execute(searchRequest())).thenReturn(CompletableFuture.completedFuture(chats));
    }

    private ObjectNode chat(long chatId, long groupId, boolean channel) {
        var chat = method("chat").put("id", chatId).put("title", "Chat " + groupId);
        chat.set(
                "type",
                method("chatTypeSupergroup")
                        .put("supergroup_id", groupId)
                        .put("is_channel", channel));
        when(client.execute(method("getChat").put("chat_id", chatId)))
                .thenReturn(CompletableFuture.completedFuture(chat));
        return chat;
    }

    private ObjectNode group(long groupId, boolean channel) {
        var group = method("supergroup").put("id", groupId).put("is_channel", channel);
        group.putObject("usernames").putArray("active_usernames").add("public_" + groupId);
        when(client.execute(method("getSupergroup").put("supergroup_id", groupId)))
                .thenReturn(CompletableFuture.completedFuture(group));
        return group;
    }

    private ObjectNode details(long groupId) {
        return method("getSupergroupFullInfo").put("supergroup_id", groupId);
    }

    private GroupSearchProvider.Results search(GroupSearchProvider.Scope scope) {
        return provider.search("  Cafe\u0301\t \u00a0Java  ", scope).toCompletableFuture().join();
    }

    @Test
    void groupSearchNormalizesAndMapsPublicMetadata() {
        discover(-1000000000042L, -52);
        chat(-1000000000042L, 42, false);
        chat(-52, 52, true);
        group(42, false)
                .put("member_count", 15)
                .putObject("verification_status")
                .put("is_verified", true)
                .put("is_fake", false)
                .put("is_scam", false);
        when(client.execute(details(42)))
                .thenReturn(
                        CompletableFuture.completedFuture(
                                method("supergroupFullInfo")
                                        .put("description", "Language group")
                                        .put("member_count", 21)));
        var chats = search(GROUPS).chats();
        assertThat(chats).hasSize(1);
        var result = chats.getFirst();
        assertThat(result)
                .isEqualTo(
                        new PublicChat(
                                -1000000000042L,
                                42L,
                                "Chat 42",
                                "public_42",
                                "https://t.me/public_42",
                                "Language group",
                                PublicChat.Type.GROUP,
                                21,
                                true,
                                false,
                                false,
                                result.retrievedAt()));
        assertThat(result.retrievedAt()).isNotNull();
        verify(client, never()).execute(method("getSupergroup").put("supergroup_id", 52L));
    }

    @Test
    void channelSearchRetainsWarningsAndUsesSubscriberCount() {
        discover(-1, -2);
        chat(-1, 1, false);
        chat(-2, 2, true);
        group(2, true)
                .put("member_count", 321)
                .putObject("verification_status")
                .put("is_scam", true)
                .put("is_fake", true);
        when(client.execute(details(2)))
                .thenReturn(
                        CompletableFuture.completedFuture(
                                method("supergroupFullInfo").put("member_count", 0)));
        var chats = search(CHANNELS).chats();
        assertThat(chats).hasSize(1);
        var result = chats.getFirst();
        assertThat(result.type()).isEqualTo(PublicChat.Type.CHANNEL);
        assertThat(result.memberCount()).isEqualTo(321);
        assertThat(result.scam()).isTrue();
        assertThat(result.fake()).isTrue();
        assertThat(result.verified()).isNull();
    }

    @Test
    void combinedResultsPreserveOrderDeduplicateAndPageWithoutFurtherRequests() {
        discover(-2, -2, -1, -3);
        for (long id : new long[] {1, 2}) {
            chat(-id, id, id == 2);
            group(id, id == 2);
            when(client.execute(details(id)))
                    .thenReturn(CompletableFuture.completedFuture(method("supergroupFullInfo")));
        }
        var results =
                new TdLibGroupSearchProvider(client, 2)
                        .search("Café Java", ALL)
                        .toCompletableFuture()
                        .join();
        assertThat(results.chats()).extracting(PublicChat::chatId).containsExactly(-2L, -1L);
        assertThat(results.page(0, 1)).containsExactly(results.chats().getFirst());
        assertThat(results.page(1, 1)).containsExactly(results.chats().getLast());
        assertThat(results.page(Integer.MAX_VALUE, 2)).isEmpty();
        assertThatThrownBy(() -> results.page(-1, 2)).isInstanceOf(IllegalArgumentException.class);
        verify(client).execute(searchRequest());
        verify(client).execute(method("getChat").put("chat_id", -2L));
        verify(client, never()).execute(method("getChat").put("chat_id", -3L));
    }

    @Test
    void filtersBeforeLimitingAndIgnoresInvalidPublicNames() {
        discover(-1, -2, -3);
        for (long id = 1; id <= 3; id++) chat(-id, id, false);
        group(1, false).putObject("usernames").putArray("active_usernames").add("invalid/name");
        group(2, false);
        when(client.execute(details(2)))
                .thenReturn(CompletableFuture.completedFuture(method("supergroupFullInfo")));
        var result =
                new TdLibGroupSearchProvider(client, 1)
                        .search("Café Java", ALL)
                        .toCompletableFuture()
                        .join();
        assertThat(result.chats()).extracting(PublicChat::chatId).containsExactly(-2L);
        verify(client, never()).execute(details(1));
        verify(client, never()).execute(method("getChat").put("chat_id", -3L));
    }

    @Test
    void floodWaitOnDiscoveryDoesNotRetry() {
        when(client.isReady()).thenReturn(true);
        var flood = new TelegramApiException("Rate limited", 429, 35);
        when(client.execute(searchRequest())).thenReturn(CompletableFuture.failedFuture(flood));
        assertThatThrownBy(() -> search(ALL)).hasCause(flood);
        verify(client).execute(any());
    }

    @Test
    void emptyResults() {
        discover();
        assertThat(search(ALL).chats()).isEmpty();
        verify(client).execute(any());
    }

    @Test
    void excludesPersonalPrivateRestrictedAndInaccessibleChats() {
        discover(1, -2, -3, -4, -5, -6, -7, -8);
        chat(1, 1, false).set("type", method("chatTypePrivate"));
        chat(-2, 2, false).set("type", method("chatTypeBasicGroup"));
        for (long id = 3; id <= 8; id++) chat(-id, id, false);
        group(3, false).remove("usernames");
        group(4, false).put("is_direct_messages_group", true);
        group(5, false).set("status", method("chatMemberStatusBanned"));
        group(6, false).putObject("restriction_info").put("restriction_reason", "Blocked");
        group(7, false);
        when(client.execute(details(7)))
                .thenReturn(
                        CompletableFuture.failedFuture(
                                new TelegramApiException("Forbidden", 403, null)));
        when(client.execute(method("getSupergroup").put("supergroup_id", 8L)))
                .thenReturn(
                        CompletableFuture.failedFuture(
                                new TelegramApiException("Gone", 400, null)));
        assertThat(search(ALL).chats()).isEmpty();
    }

    @Test
    void missingOrTimedOutDetailsRetainUsableResults() {
        discover(-1, -2);
        chat(-1, 1, true);
        group(1, true).put("member_count", 0);
        chat(-2, 2, false);
        group(2, false).put("member_count", 23);
        when(client.execute(details(1)))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException()));
        when(client.execute(details(2)))
                .thenReturn(
                        CompletableFuture.failedFuture(
                                new TelegramApiException("Unavailable", 503, null)));
        var chats = search(ALL).chats();
        assertThat(chats).extracting(PublicChat::memberCount).containsExactly(null, 23);
        assertThat(chats).extracting(PublicChat::description).containsOnlyNulls();
        assertThat(chats.getFirst().fake()).isNull();
    }

    @Test
    void invalidQueriesNeverReachTdlib() {
        for (var input : new String[] {null, "  ", "a".repeat(129), "a\0b"})
            assertThatThrownBy(() -> provider.search(input, ALL))
                    .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(client);
    }

    @Test
    void unavailableSessionDoesNotSearch() {
        assertThatThrownBy(() -> search(ALL)).hasCauseInstanceOf(IllegalStateException.class);
        verify(client, never()).execute(any());
    }

    @Test
    void searchTimeoutIsNotAnEmptyResult() {
        when(client.isReady()).thenReturn(true);
        when(client.execute(searchRequest()))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException()));
        assertThatThrownBy(() -> search(ALL)).hasCauseInstanceOf(TimeoutException.class);
        verify(client).execute(any());
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 429})
    void sessionFailuresDuringEnrichmentArePropagated(int code) {
        discover(-1);
        chat(-1, 1, false);
        group(1, false);
        var error = new TelegramApiException("Session error", code, code == 429 ? 30 : null);
        when(client.execute(details(1))).thenReturn(CompletableFuture.failedFuture(error));
        assertThatThrownBy(() -> search(ALL)).hasRootCause(error);
        verify(client).execute(details(1));
    }

    @Test
    void limitsConcurrentLookupsAndPreservesOrderAcrossBatches() {
        discover(-1, -2, -3, -4, -5);
        var pending = new CompletableFuture<JsonNode>();
        when(client.execute(method("getChat").put("chat_id", -1L))).thenReturn(pending);
        for (long id = 2; id <= 5; id++) chat(-id, id, false).set("type", method("chatTypeSecret"));
        var result = provider.search("Café Java", ALL).toCompletableFuture();
        verify(client, never()).execute(method("getChat").put("chat_id", -5L));
        assertThat(result).isNotDone();
        pending.complete(method("chat").put("id", -1L).set("type", method("chatTypePrivate")));
        assertThat(result.join().chats()).isEmpty();
        verify(client).execute(method("getChat").put("chat_id", -5L));
    }
}

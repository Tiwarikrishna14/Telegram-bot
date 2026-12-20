package com.smartai.telegrambot;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.constants.TelegramConstants;
import com.smartai.telegrambot.controller.TelegramWebhookController;
import com.smartai.telegrambot.dispatcher.TelegramUpdateDispatcher;
import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.feature.*;
import com.smartai.telegrambot.handler.*;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.persistence.UpdateMode;
import com.smartai.telegrambot.receiver.TelegramPollingReceiver;
import com.smartai.telegrambot.service.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

class BotRuntimeTest {
    private final TelegramApiService api =
            mock(
                    TelegramApiService.class,
                    withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private final TelegramProperties properties = new TelegramProperties();
    private final FeatureConversations conversations = new FeatureConversations();
    private final TelegramKeyboardService keyboard =
            new TelegramKeyboardService(Optional.empty(), conversations);
    private final CommandHandler commands = new CommandHandler(api, keyboard);
    private final FeatureRegistry features =
            new FeatureRegistry(
                    List.of(new MenuHandler(api, keyboard, Optional.empty()), commands),
                    Optional.empty());
    private final TelegramMessageHandler handler =
            new TelegramMessageHandler(features, api, keyboard, conversations, Optional.empty());
    private final TelegramUpdateDispatcher dispatcher =
            new TelegramUpdateDispatcher(handler, new UpdateDeduplicationService());
    private final BotRegistry registry =
            new BotRegistry(
                    api,
                    new TelegramPollingReceiver(api, dispatcher, properties),
                    properties,
                    features);

    private BotContext bot(int id, UpdateMode mode) {
        return new BotContext(
                id,
                100 + id,
                "name" + id,
                id == 1 ? BotType.MASTER : BotType.MANAGED,
                mode,
                "token" + id,
                "secret_0" + id,
                true,
                id == 1);
    }

    @BeforeEach
    void configure() {
        properties.getWebhook().setUrl("https://example.org/api/telegram/webhook");
        properties.getPolling().setFixedDelay(5);
        when(api.getWebhookInfo(any())).thenReturn(new WebhookInfo(""));
        when(api.getMe("token1")).thenReturn(new BotUser(101L, "name1"));
        when(api.getMe("token2")).thenReturn(new BotUser(102L, "name2"));
    }

    @AfterEach
    void close() {
        registry.close();
    }

    @Test
    void rejectsDuplicateFeatureCodes() {
        assertThatThrownBy(() -> new FeatureRegistry(List.of(commands, commands), Optional.empty()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate feature code");
    }

    @Test
    void routesCallbacksAndConsumesOnlyTheOriginatingUsersNextReply() throws Exception {
        var feature =
                mock(BotFeature.class, withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        when(feature.metadata())
                .thenReturn(new BotFeature.Metadata("test", "Test", "", List.of(), Set.of(), true));
        var routing = new FeatureRegistry(List.of(feature), Optional.empty());
        var state = new FeatureConversations();
        var updates =
                new TelegramUpdateDispatcher(
                        new TelegramMessageHandler(routing, api, keyboard, state, Optional.empty()),
                        new UpdateDeduplicationService());
        var first = bot(1, UpdateMode.WEBHOOK);
        var second = bot(2, UpdateMode.WEBHOOK);
        var callback =
                new ObjectMapper()
                        .readValue(
                                """
            {"update_id":1,"callback_query":{"id":"q","data":"test","from":{"id":55},
              "message":{"chat":{"id":55,"type":"private"}}}}
            """,
                                Update.class);
        updates.dispatch(first, callback);
        verify(api).answerCallbackQuery(first, "q");
        verify(feature)
                .execute(
                        new BotFeature.Request(
                                first,
                                callback.callbackQuery().message(),
                                callback.callbackQuery(),
                                false,
                                true,
                                List.of()));
        state.awaitReply(first.id(), 55, 55, "test");
        var message = new Message(2L, new Chat(55L, "private", null), new User(55L, null), "next");
        updates.dispatch(second, new Update(2L, message));
        updates.dispatch(
                first,
                new Update(2L, new Message(3L, message.chat(), new User(56L, null), "other")));
        updates.dispatch(first, new Update(3L, message));
        updates.dispatch(first, new Update(4L, message));
        verify(feature)
                .execute(new BotFeature.Request(first, message, null, true, true, List.of()));
        verify(feature, times(2)).execute(any());
    }

    @Test
    void bootstrapsConfiguredBotWithoutDatabase() {
        properties.setToken("token1");
        properties.setMode(com.smartai.telegrambot.config.TelegramBotMode.WEBHOOK);
        properties.getWebhook().setSecretToken("secret_01");
        var initializer =
                new TelegramBotInitializer(
                        api, properties, registry, Optional.empty(), Optional.empty());
        initializer.refresh();
        initializer.refresh();
        var legacy = registry.legacy().orElseThrow();
        assertThat(legacy.telegramBotId()).isEqualTo(101L);
        assertThat(legacy.type()).isEqualTo(BotType.MASTER);
        verify(api).setWebhook(legacy, properties.getWebhook().getUrl());
        verify(api, never()).deleteWebhook(any());
    }

    @Test
    void keepsOriginAcrossAsyncWebhooksAndLegacyPath() throws Exception {
        var first = bot(1, UpdateMode.WEBHOOK);
        var second = bot(2, UpdateMode.WEBHOOK);
        registry.register(first);
        registry.register(second);
        verify(api).setWebhook(second, "https://example.org/api/telegram/webhook/2");
        var queue = new ArrayDeque<Runnable>();
        var mvc =
                MockMvcBuilders.standaloneSetup(
                                new TelegramWebhookController(registry, dispatcher, queue::add))
                        .build();
        String path = "/api/telegram/webhook";
        String header = "X-Telegram-Bot-Api-Secret-Token";
        String body =
                """
            {"update_id":7,"message":{"chat":{"id":55,"type":"private"},"text":"/start"}}
            """;
        for (String suffix : List.of("/2", "/999")) {
            mvc.perform(
                            post(path + suffix)
                                    .header(header, first.webhookSecret())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andExpect(status().isUnauthorized());
        }
        for (String suffix : List.of("", "/1", "/2")) {
            mvc.perform(
                            post(path + suffix)
                                    .header(
                                            header,
                                            suffix.equals("/2")
                                                    ? second.webhookSecret()
                                                    : first.webhookSecret())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andExpect(status().isOk());
        }
        assertThat(queue).hasSize(3);
        while (!queue.isEmpty()) queue.removeLast().run();
        var reply =
                new SendMessageRequest(
                        55L,
                        TelegramConstants.WELCOME,
                        keyboard.mainKeyboard(second, List.of("Main Menu", "Help")));
        verify(api).sendMessage(first, reply);
        verify(api).sendMessage(second, reply);
        dispatcher.dispatch(
                second,
                new Update(8L, new Message(3L, new Chat(55L, "private", null), null, " My Usage")));
        verify(api)
                .sendMessage(
                        second,
                        new SendMessageRequest(
                                55L,
                                "That action is unavailable.",
                                keyboard.mainKeyboard(second, List.of("Main Menu", "Help"))));
    }

    @Test
    @Timeout(10)
    void pollsIndependentlyAndStopsBeforeSwitchingMode() throws Exception {
        var first = bot(1, UpdateMode.LONG_POLLING);
        var second = bot(2, UpdateMode.LONG_POLLING);
        var workers = new ConcurrentHashMap<Long, Thread>();
        var received = new CountDownLatch(2);
        when(api.getUpdates(any(), anyLong(), anyInt(), anyInt()))
                .thenAnswer(
                        call -> {
                            BotContext bot = call.getArgument(0);
                            long offset = call.getArgument(1);
                            workers.put(bot.id(), Thread.currentThread());
                            if (offset == 0) return List.of(new Update(bot.id() * 10, null));
                            if (offset == bot.id() * 10 + 1) received.countDown();
                            Thread.sleep(30000);
                            return List.of();
                        });
        registry.register(first);
        registry.register(first);
        registry.register(second);
        assertThat(received.await(4, TimeUnit.SECONDS)).isTrue();
        verify(api, never()).deleteWebhook(first);
        verify(api).getUpdates(eq(first), eq(0L), anyInt(), anyInt());
        var webhook = bot(1, UpdateMode.WEBHOOK);
        registry.register(webhook);
        assertThat(workers.get(1L).isAlive()).isFalse();
        assertThat(workers.get(2L).isAlive()).isTrue();
        assertThat(registry.active(1)).contains(webhook);
        registry.close();
        assertThat(workers.get(2L).isAlive()).isFalse();
    }

    @Test
    void rejectsWrongCredentialsBeforeConfiguringTransport() {
        when(api.getMe("token2")).thenReturn(new BotUser(101L, "name1"));
        var second = bot(2, UpdateMode.WEBHOOK);
        assertThatThrownBy(() -> registry.register(second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(registry.active(2)).isEmpty();
        verify(api, never()).setWebhook(any(), anyString());
    }

    @Test
    void sharedClientUsesPerBotCredentials() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new TelegramApiService(builder.build(), new ObjectMapper());
        for (int id : List.of(1, 2)) {
            server.expect(requestTo("https://api.telegram.org/bottoken" + id + "/sendMessage"))
                    .andRespond(
                            withSuccess("{\"ok\":true,\"result\":{}}", MediaType.APPLICATION_JSON));
        }
        for (int id : List.of(1, 2))
            client.sendMessage(
                    bot(id, UpdateMode.WEBHOOK), new SendMessageRequest(12L, "hello", null));
        server.verify();
    }

    @Test
    void classifiesPollConflictsWithoutExposingTelegramData() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new TelegramApiService(builder.build(), new ObjectMapper());
        server.expect(requestTo("https://api.telegram.org/bottoken1/getUpdates"))
                .andRespond(
                        withStatus(HttpStatus.CONFLICT)
                                .body(
                                        """
                {"ok":false,"error_code":409,"description":"Conflict: terminated by other getUpdates request; sensitive-content"}
                """));
        var error =
                assertThrowsApiFailure(
                        () -> client.getUpdates(bot(1, UpdateMode.LONG_POLLING), 0, 30, 100));
        assertThat(error.getOperation()).isEqualTo("getUpdates");
        assertThat(error.getStatusCode()).isEqualTo(409);
        assertThat(error.getReason()).isEqualTo("competing_poller");
        server.verify();
    }

    @Test
    void preservesRetryAfterAndDistinguishesFailedRepliesFromTransportErrors() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new TelegramApiService(builder.build(), new ObjectMapper());
        server.expect(requestTo("https://api.telegram.org/bottoken1/sendMessage"))
                .andRespond(
                        withStatus(HttpStatus.TOO_MANY_REQUESTS)
                                .body(
                                        """
                {"ok":false,"error_code":429,"description":"sensitive-content","parameters":{"retry_after":40}}
                """));
        server.expect(requestTo("https://api.telegram.org/bottoken2/getUpdates"))
                .andRespond(
                        withException(new java.net.SocketTimeoutException("sensitive-content")));
        var context = bot(1, UpdateMode.LONG_POLLING);
        var reply =
                assertThrowsApiFailure(
                        () ->
                                client.sendMessage(
                                        context, new SendMessageRequest(10L, "test", null)));
        assertThat(reply.getOperation()).isEqualTo("sendMessage");
        assertThat(reply.getRetryAfter()).isEqualTo(40);
        var blocked = assertThrowsApiFailure(() -> client.getUpdates(context, 0, 30, 100));
        assertThat(blocked.getStatusCode()).isEqualTo(429);
        var timeout =
                assertThrowsApiFailure(
                        () -> client.getUpdates(bot(2, UpdateMode.LONG_POLLING), 0, 30, 100));
        assertThat(timeout.getReason()).isEqualTo("SocketTimeoutException");
        assertThat(timeout.getStatusCode()).isNull();
        server.verify();
    }

    private TelegramApiException assertThrowsApiFailure(
            org.junit.jupiter.api.function.Executable call) {
        var error = Assertions.assertThrows(TelegramApiException.class, call);
        assertThat(error.getMessage()).doesNotContain("token1", "sensitive-content");
        assertThat(error.getReason()).doesNotContain("token1", "sensitive-content");
        return error;
    }

    @Test
    void sendsPlainReplyWithoutNullMarkupAndClassifiesTelegramRejection() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new TelegramApiService(builder.build(), new ObjectMapper());
        server.expect(requestTo("https://api.telegram.org/bottoken1/sendMessage"))
                .andExpect(
                        org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                                .json(
                                        "{\"chat_id\":10,\"text\":\"denied\"}",
                                        org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(
                        withBadRequest()
                                .body(
                                        """
                {"ok":false,"error_code":400,"description":"Bad Request: chat not found sensitive-content"}
                """));
        var error =
                assertThrowsApiFailure(
                        () ->
                                client.sendMessage(
                                        bot(1, UpdateMode.WEBHOOK),
                                        new SendMessageRequest(10L, "denied", null)));
        assertThat(error.getReason()).isEqualTo("chat_not_found");
        server.verify();
    }

    @Test
    void buildsOrderedRowsFromMetadataAndRestoresTheMenuAfterNavigation() {
        var bot = bot(2, UpdateMode.WEBHOOK);
        var extra =
                mock(BotFeature.class, withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        when(extra.metadata())
                .thenReturn(
                        new BotFeature.Metadata(
                                "extra",
                                "Extra",
                                "",
                                List.of(new BotCommand("extra", "Example")),
                                Set.of("Zed", "Alpha"),
                                true));
        var registry =
                new FeatureRegistry(
                        List.of(extra, commands, new MenuHandler(api, keyboard, Optional.empty())),
                        Optional.empty());
        var actions = registry.menuActions(registry.enabled(bot.id()));
        var menu = (ReplyKeyboard) keyboard.mainKeyboard(bot, actions);
        assertThat(menu.keyboard())
                .containsExactly(List.of("Main Menu", "Help"), List.of("Alpha", "Zed"));
        assertThat(menu.persistent()).isTrue();
        assertThat(menu.oneTimeKeyboard()).isFalse();
        assertThat(registry.initialize(bot))
                .extracting(BotCommand::command)
                .containsExactly("start", "menu", "back", "cancel", "help", "extra");
        var chat = new Chat(55L, "private", null);
        var actor = new User(55L, null);
        var prompt = new Message(1L, chat, actor, "Help");
        var request = new BotFeature.Request(bot, prompt, null, false, true, actions);
        conversations.awaitReply(bot.id(), 55, 55, "help");
        assertThat(((ReplyKeyboard) keyboard.replyKeyboard(request)).keyboard())
                .containsExactly(List.of("Back", "Cancel"));
        var router =
                new TelegramMessageHandler(
                        registry, api, keyboard, conversations, Optional.empty());
        for (var text : List.of("Back", "Cancel", "/back", "/cancel", "/start", " Main Menu")) {
            conversations.awaitReply(bot.id(), 55, 55, "help");
            router.handle(bot, new Message(2L, chat, actor, text));
            assertThat(conversations.awaitingReply(bot.id(), 55, 55)).isFalse();
        }
        verify(api, times(6))
                .sendMessage(bot, new SendMessageRequest(55L, TelegramConstants.WELCOME, menu));
    }

    @Test
    void retriesTransientReadsOnlyThreeTimesAndRejectsInvalidCredentialsImmediately() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new TelegramApiService(builder.build(), new ObjectMapper());
        server.expect(
                        org.springframework.test.web.client.ExpectedCount.times(3),
                        requestTo("https://api.telegram.org/bottoken1/getMe"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("sensitive-content"));
        server.expect(requestTo("https://api.telegram.org/bottoken2/getMe"))
                .andRespond(
                        withStatus(HttpStatus.UNAUTHORIZED)
                                .body("{\"ok\":false,\"description\":\"sensitive-content\"}"));
        var temporary = assertThrowsApiFailure(() -> client.getMe("token1"));
        assertThat(temporary.getStatusCode()).isEqualTo(502);
        assertThat(assertThrowsApiFailure(() -> client.getMe("token2")).getStatusCode())
                .isEqualTo(401);
        server.verify();
    }

    @Test
    void retriesExplicitTelegramFloodRejectionAfterTheRequestedDelay() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new TelegramApiService(builder.build(), new ObjectMapper());
        var endpoint = "https://api.telegram.org/bottoken2/sendMessage";
        server.expect(requestTo(endpoint))
                .andRespond(
                        withStatus(HttpStatus.TOO_MANY_REQUESTS)
                                .body("{\"ok\":false,\"parameters\":{\"retry_after\":1}}"));
        server.expect(requestTo(endpoint))
                .andRespond(withSuccess("{\"ok\":true,\"result\":{}}", MediaType.APPLICATION_JSON));
        long start = System.nanoTime();
        client.sendMessage(bot(2, UpdateMode.WEBHOOK), new SendMessageRequest(55L, "ok", null));
        assertThat(System.nanoTime() - start).isGreaterThanOrEqualTo(TimeUnit.SECONDS.toNanos(1));
        server.verify();
    }

    @Test
    @Timeout(5)
    void permanentPollFailureRetiresWorkerWithoutRetrying() throws Exception {
        var context = bot(2, UpdateMode.LONG_POLLING);
        when(api.getUpdates(eq(context), anyLong(), anyInt(), anyInt()))
                .thenThrow(new TelegramApiException("unauthorized", 401, null));
        registry.register(context);
        while (registry.active(context.id()).isPresent()) Thread.sleep(10);
        verify(api).getUpdates(eq(context), anyLong(), anyInt(), anyInt());
    }

    @Test
    void queuedWebhooksCannotRunAfterShutdown() {
        var context = bot(2, UpdateMode.WEBHOOK);
        registry.register(context);
        var queue = new ArrayDeque<Runnable>();
        var webhook = new TelegramWebhookController(registry, dispatcher, queue::add);
        var update =
                new Update(
                        987L,
                        new Message(
                                42L,
                                new Chat(55L, "private", null),
                                new User(55L, null),
                                "/start"));
        assertThat(webhook.receive(2L, "bad secret", update).getStatusCode().value())
                .isEqualTo(401);
        assertThat(webhook.receive(2L, context.webhookSecret(), update).getStatusCode().value())
                .isEqualTo(200);
        registry.close();
        queue.remove().run();
        assertThat(registry.find(2)).isEmpty();
        verify(api, never()).sendMessage(any(), any());
        assertThatThrownBy(() -> registry.register(context))
                .isInstanceOf(IllegalStateException.class);
    }
}

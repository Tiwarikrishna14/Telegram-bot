package com.smartai.telegrambot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.*;
import com.smartai.telegrambot.handler.ChatHandler;
import com.smartai.telegrambot.handler.MenuHandler;
import com.smartai.telegrambot.handler.TelegramMessageHandler;
import com.smartai.telegrambot.persistence.BotFeatureRepository;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.persistence.Status;
import com.smartai.telegrambot.persistence.UpdateMode;
import com.smartai.telegrambot.service.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class IndependentFeatureRoutingTest {
    private final TelegramApiService api = mock(TelegramApiService.class);
    private final FeatureConversations conversations = new FeatureConversations();
    private final TelegramKeyboardService keyboard =
            new TelegramKeyboardService(Optional.empty(), conversations);
    private final WorkflowFeature workflow = new WorkflowFeature(conversations);
    private final BotContext firstBot = bot(10);
    private final BotContext secondBot = bot(11);
    private final Chat chat = new Chat(55L, "private", null);
    private final User user = new User(55L, null);

    @Test
    void routesCommandMenuAndFeatureOwnedCallbackWithoutChatServices() {
        var registry = new FeatureRegistry(List.of(workflow), Optional.empty());
        var handler = handler(registry);

        assertThat(registry.availableCommands(firstBot.id(), Status.ACTIVE))
                .extracting(BotCommand::command)
                .containsExactly("flow");
        handler.handle(firstBot, message("/flow"));
        handler.handle(firstBot, message("Flow"));
        handler.callback(firstBot, callback("flow:next:page_2"));

        assertThat(workflow.requests).hasSize(3);
        assertThat(workflow.requests.get(0).continuation()).isFalse();
        assertThat(workflow.requests.get(1).continuation()).isFalse();
        assertThat(workflow.requests.get(2).callback().data()).isEqualTo("flow:next:page_2");
        assertThat(workflow.callbackActions).containsExactly("next:page_2");
        verify(api).answerCallbackQuery(firstBot, "callback");
        verifyNoMoreInteractions(api);
    }

    @Test
    void executesIndependentCommandWhenChatsAreDisabledWithoutSelectingAChat() {
        var chatService =
                mock(
                        ConversationService.class,
                        withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        var chats = new ChatHandler(api, keyboard, chatService);
        var assignment = mock(BotFeatureRepository.class);
        when(assignment.enabled(firstBot.id(), Status.ACTIVE))
                .thenAnswer(call -> List.of(enabledRow("flow")));
        var registry = new FeatureRegistry(List.of(chats, workflow), Optional.of(assignment));

        assertThat(registry.enabled(firstBot.id())).doesNotContainKey("chats");
        handler(registry).handle(firstBot, message("/flow"));

        assertThat(workflow.requests).hasSize(1);
        verifyNoInteractions(chatService);
    }

    @Test
    void pendingReplySupportsMultipleStepsAndIsolatedByBotAndUser() {
        var handler = handler(new FeatureRegistry(List.of(workflow), Optional.empty()));
        handler.handle(firstBot, message("/flow"));
        handler.handle(secondBot, message("/flow"));

        handler.handle(firstBot, message("first"));
        assertThat(conversations.awaitingReply(firstBot.id(), 55, 55)).isTrue();
        assertThat(conversations.awaitingReply(secondBot.id(), 55, 55)).isTrue();
        handler.handle(firstBot, message("second"));
        handler.handle(secondBot, message("first"));
        handler.handle(secondBot, message("second"));

        assertThat(workflow.completed).containsExactly("10:first/second", "11:first/second");
        assertThat(conversations.awaitingReply(firstBot.id(), 55, 55)).isFalse();
        assertThat(conversations.awaitingReply(secondBot.id(), 55, 55)).isFalse();
    }

    @Test
    void explicitFeatureSwitchReplacesPendingReplyAndNavigationClearsIt() {
        var other = new RecordingFeature("other", "/other", "Other", Set.of(), false);
        var registry = new FeatureRegistry(List.of(workflow, other), Optional.empty());
        var handler = handler(registry);
        conversations.awaitReply(firstBot.id(), 55, 55, "flow");

        handler.handle(firstBot, message("/other"));
        assertThat(conversations.awaitingReply(firstBot.id(), 55, 55)).isFalse();
        handler.handle(firstBot, message("/flow"));
        handler.handle(firstBot, message("/cancel"));
        assertThat(conversations.awaitingReply(firstBot.id(), 55, 55)).isFalse();
        handler.handle(firstBot, message("continuation"));

        assertThat(workflow.requests).hasSize(1);
        assertThat(other.requests).hasSize(1);
    }

    @Test
    void disabledFeatureRejectsCommandsCallbacksAndPendingContinuations() {
        var enabled = new AtomicBoolean(true);
        var assignment = mock(BotFeatureRepository.class);
        var row =
                new BotFeatureRepository.Enabled() {
                    public String getCode() {
                        return "flow";
                    }

                    public boolean getShowKeyboard() {
                        return true;
                    }
                };
        when(assignment.enabled(firstBot.id(), Status.ACTIVE))
                .thenAnswer(call -> enabled.get() ? List.of(row) : List.of());
        var registry = new FeatureRegistry(List.of(workflow), Optional.of(assignment));
        var handler = handler(registry);
        conversations.awaitReply(firstBot.id(), 55, 55, "flow");
        enabled.set(false);

        handler.handle(firstBot, message("/flow"));
        handler.callback(firstBot, callback("flow:next:page_2"));
        handler.handle(firstBot, message("continue"));

        assertThat(workflow.requests).isEmpty();
        assertThat(conversations.awaitingReply(firstBot.id(), 55, 55)).isFalse();
    }

    @Test
    void
            unavailableCapabilityBlocksCommandsCallbacksAndContinuationsWithoutBlockingOtherFeatures() {
        var ready = new AtomicBoolean(true);
        var dependent =
                new RecordingFeature(
                        "dependent",
                        "/dependent",
                        "Dependent",
                        Set.of("next"),
                        false,
                        new BotFeature.Capability(
                                "provider", botId -> ready.get() && botId == firstBot.id()));
        var registry = new FeatureRegistry(List.of(dependent, workflow), Optional.empty());
        var router = handler(registry);
        assertThat(registry.available("absent", firstBot.id())).isFalse();
        assertThat(registry.available("dependent", secondBot.id())).isFalse();
        router.handle(firstBot, message("/dependent"));
        ready.set(false);
        conversations.awaitReply(firstBot.id(), 55, 55, "dependent");
        router.handle(firstBot, message("reply"));
        router.handle(firstBot, message("/dependent"));
        router.handle(firstBot, message("Dependent"));
        router.callback(firstBot, callback("dependent:next:1"));
        assertThat(dependent.requests).hasSize(1);
        verify(api, times(4))
                .sendMessage(eq(firstBot), argThat(reply -> reply.text().contains("unavailable")));
        router.handle(firstBot, message("/flow"));
        assertThat(workflow.requests).hasSize(1);
        ready.set(true);
        router.callback(firstBot, callback("dependent:next:1"));
        assertThat(dependent.requests).hasSize(2);
    }

    @Test
    void failingProviderCheckDoesNotBreakUnrelatedFeatures() {
        var unavailable =
                new RecordingFeature(
                        "broken",
                        "/broken",
                        "Broken",
                        Set.of(),
                        false,
                        new BotFeature.Capability(
                                "provider",
                                id -> {
                                    throw new IllegalStateException();
                                }));
        var registry = new FeatureRegistry(List.of(unavailable, workflow), Optional.empty());
        assertThat(registry.available("broken", firstBot.id())).isFalse();
        handler(registry).handle(firstBot, message("/flow"));
        assertThat(workflow.requests).hasSize(1);
    }

    @Test
    void navigationCancelsFeatureStateWithOrWithoutTheMenu() {
        var registry = new FeatureRegistry(List.of(workflow), Optional.empty());
        var router = handler(registry);
        for (String navigation : List.of("Cancel", "Back", "/cancel", "/back")) {
            router.handle(firstBot, message("/flow"));
            router.handle(firstBot, message(navigation));
            assertThat(workflow.steps).isEmpty();
            assertThat(conversations.awaitingReply(firstBot.id(), 55, 55)).isFalse();
        }
    }

    @Test
    void routesLegacyChatCallbacksAndRejectsMalformedOrOversizedCallbacks() {
        var chatService =
                mock(
                        ConversationService.class,
                        withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        var chatHandler = new ChatHandler(api, keyboard, chatService);
        var menu = new MenuHandler(api, keyboard, Optional.empty());
        var registry = new FeatureRegistry(List.of(menu, chatHandler, workflow), Optional.empty());

        assertThat(registry.callbackCode("chats:select:123")).contains("chats");
        assertThat(registry.callbackCode("chats")).contains("chats");
        assertThat(registry.callbackCode("flow")).contains("flow");
        assertThat(registry.callbackCode("flow:unknown:1")).isEmpty();
        assertThat(registry.callbackCode("flow:next:")).isEmpty();
        assertThat(registry.callbackCode("flow:next:" + "x".repeat(65))).isEmpty();

        var handler = handler(registry);
        handler.callback(firstBot, callback("chats:cancel:123"));
        handler.handle(firstBot, message("/cancel"));

        verify(chatService).register(any());
        verify(chatService).cancelRemoval(any(), eq(123L));
        verify(chatService).cancelPendingActionIfPresent(any());
    }

    @Test
    void unmatchedTextAndMediaDoNotInvokeDisabledChats() {
        var chatService =
                mock(
                        ConversationService.class,
                        withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        var chats = new ChatHandler(api, keyboard, chatService);
        var assignment = mock(BotFeatureRepository.class);
        when(assignment.enabled(firstBot.id(), Status.ACTIVE))
                .thenAnswer(call -> List.of(enabledRow("flow")));
        var registry = new FeatureRegistry(List.of(chats, workflow), Optional.of(assignment));
        var handler = handler(registry);
        handler.handle(firstBot, message("unmatched"));
        handler.handle(
                firstBot,
                new Message(
                        2L,
                        chat,
                        user,
                        null,
                        null,
                        List.of(new PhotoSize("photo", "photo", 1, 1, null)),
                        null));

        assertThat(workflow.requests).isEmpty();
        verifyNoInteractions(chatService);
        verify(api, times(2)).sendMessage(eq(firstBot), any());
    }

    @Test
    void malformedCallbackIsAcknowledgedButNotDispatched() {
        handler(new FeatureRegistry(List.of(workflow), Optional.empty()))
                .callback(firstBot, callback("flow:next:"));

        assertThat(workflow.requests).isEmpty();
        verify(api).answerCallbackQuery(firstBot, "callback");
        verifyNoMoreInteractions(api);
    }

    private static BotFeatureRepository.Enabled enabledRow(String code) {
        return new BotFeatureRepository.Enabled() {
            public String getCode() {
                return code;
            }

            public boolean getShowKeyboard() {
                return true;
            }
        };
    }

    private TelegramMessageHandler handler(FeatureRegistry registry) {
        return new TelegramMessageHandler(registry, api, keyboard, conversations, Optional.empty());
    }

    private Message message(String text) {
        return new Message(1L, chat, user, text);
    }

    private CallbackQuery callback(String data) {
        return new CallbackQuery("callback", user, message(""), data);
    }

    private static BotContext bot(long id) {
        return new BotContext(
                id,
                100 + id,
                "managed" + id,
                BotType.MANAGED,
                UpdateMode.WEBHOOK,
                "token" + id,
                "secret" + id,
                true,
                false);
    }

    private static final class WorkflowFeature implements BotFeature {
        private record Workflow(long botId, long chatId, long userId) {}

        private final FeatureConversations pending;
        private final Map<Workflow, Integer> steps = new HashMap<>();
        private final Map<Workflow, String> firstAnswers = new HashMap<>();
        private final List<Request> requests = new ArrayList<>();
        private final List<String> callbackActions = new ArrayList<>();
        private final List<String> completed = new ArrayList<>();

        @Override
        public void cancel(Request request) {
            var key =
                    new Workflow(
                            request.bot().id(),
                            request.message().chat().id(),
                            request.message().from().id());
            steps.remove(key);
            firstAnswers.remove(key);
        }

        private WorkflowFeature(FeatureConversations pending) {
            this.pending = pending;
        }

        @Override
        public Metadata metadata() {
            return new Metadata(
                    "flow",
                    "Flow",
                    "Test workflow",
                    List.of(new BotCommand("flow", "Start workflow")),
                    Set.of("Flow"),
                    true,
                    Set.of("next"),
                    false);
        }

        @Override
        public void execute(Request request) {
            requests.add(request);
            long chatId = request.message().chat().id();
            long userId = request.message().from().id();
            var workflow = new Workflow(request.bot().id(), chatId, userId);
            if (request.callback() != null) {
                var parts = request.callback().data().split(":", 3);
                callbackActions.add(parts[1] + ":" + parts[2]);
                return;
            }
            if (!request.continuation()) {
                steps.put(workflow, 1);
                pending.awaitReply(request.bot().id(), chatId, userId, "flow");
                return;
            }
            if (steps.get(workflow) == 1) {
                firstAnswers.put(workflow, request.message().text());
                steps.put(workflow, 2);
                pending.awaitReply(request.bot().id(), chatId, userId, "flow");
            } else {
                completed.add(
                        request.bot().id()
                                + ":"
                                + firstAnswers.remove(workflow)
                                + "/"
                                + request.message().text());
                steps.remove(workflow);
            }
        }
    }

    private static final class RecordingFeature implements BotFeature {
        private final Metadata metadata;
        private final List<Request> requests = new ArrayList<>();

        private RecordingFeature(
                String code,
                String command,
                String action,
                Set<String> callbacks,
                boolean fallback,
                Capability... capabilities) {
            metadata =
                    new Metadata(
                            code,
                            action,
                            "Test feature",
                            List.of(new BotCommand(command.substring(1), "Test command")),
                            Set.of(action),
                            true,
                            callbacks,
                            fallback,
                            Category.UTILITY,
                            List.of(capabilities));
        }

        @Override
        public Metadata metadata() {
            return metadata;
        }

        @Override
        public void execute(Request request) {
            requests.add(request);
        }
    }
}

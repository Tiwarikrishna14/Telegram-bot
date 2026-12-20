package com.smartai.telegrambot;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartai.telegrambot.controller.TelegramWebhookController;
import com.smartai.telegrambot.dispatcher.TelegramUpdateDispatcher;
import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.dto.TelegramDtos.BotUser;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.handler.TelegramMessageHandler;
import com.smartai.telegrambot.persistence.*;
import com.smartai.telegrambot.service.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
        properties = {
            "telegram.bot.token=",
            "server.forward-headers-strategy=framework",
            "telegram.bot.webhook.url=https://example.org/api/telegram/webhook"
        })
@ActiveProfiles("database")
@AutoConfigureMockMvc
@Import(BotRegistrationTest.Config.class)
class MasterBotTest {
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) throws Exception {
        BotRegistrationTest.properties(properties);
    }

    @Autowired MockMvc mvc;
    @Autowired TelegramMessageHandler messages;
    @Autowired TelegramApiService api;
    @Autowired BotRepository bots;
    @Autowired BotOwnerRepository owners;
    @Autowired BotRegistrationService registration;
    @Autowired BotFeatureService features;
    @Autowired BotRegistry registry;
    @Autowired ObjectMapper mapper;
    private final BotContext master =
            new BotContext(
                    -5,
                    5,
                    "master_bot",
                    BotType.MASTER,
                    UpdateMode.WEBHOOK,
                    "mock",
                    "test_master_secret",
                    true,
                    true);
    private static final long ACTOR = 801;

    @BeforeEach
    void setup() {
        reset(api);
        owners.findByTelegramUserId(ACTOR)
                .orElseGet(() -> owners.save(new BotOwner(ACTOR, Status.ACTIVE)));
        when(api.getWebhookInfo(any())).thenReturn(new WebhookInfo(""));
    }

    private long register(long telegramId) {
        String token = telegramId + ":" + UUID.randomUUID();
        when(api.getMe(token)).thenReturn(new BotUser(telegramId, "bot_" + telegramId, "Test"));
        return registration
                .register(
                        ACTOR,
                        new BotRegistrationService.Request(token, UpdateMode.WEBHOOK, null, null))
                .botId();
    }

    private Message message(long actor, String text) {
        return new Message(1L, new Chat(actor, "private", null), new User(actor, null), text);
    }

    private SendMessageRequest last(long actor) {
        var captor = ArgumentCaptor.forClass(SendMessageRequest.class);
        verify(api, atLeastOnce()).sendMessage(eq(master), captor.capture());
        var reply = captor.getValue();
        assertThat(reply.chatId()).isEqualTo(actor);
        return reply;
    }

    private SendMessageRequest text(long actor, String text) {
        clearInvocations(api);
        messages.handle(master, message(actor, text));
        return last(actor);
    }

    private SendMessageRequest press(long actor, String data) {
        clearInvocations(api);
        messages.callback(
                master, new CallbackQuery("q", new User(actor, null), message(actor, null), data));
        verify(api).answerCallbackQuery(master, "q");
        return last(actor);
    }

    private InlineButton button(SendMessageRequest request, String label) {
        var keyboard = (InlineKeyboard) request.replyMarkup();
        return keyboard.rows().stream()
                .flatMap(List::stream)
                .filter(b -> b.text().equals(label))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void registrationNavigationAndSecureForm() throws Exception {
        var home = (ReplyKeyboard) text(ACTOR, "/start").replyMarkup();
        assertThat(home.keyboard().stream().flatMap(List::stream))
                .contains(
                        "Add New Bot",
                        "My Bots",
                        "Modify Bot",
                        "Manage Features",
                        "Settings",
                        "Bot Statistics",
                        "Help");
        var add = text(ACTOR, "Add New Bot");
        assertThat(button(add, "Open BotFather").url()).isEqualTo("https://t.me/BotFather");
        var defaults = press(ACTOR, button(add, "Default Features").data());
        assertThat(button(defaults, "Register securely").url())
                .isEqualTo("https://example.org/api/bots/registrations/new?master=master_bot");
        mvc.perform(get("/api/bots/registrations/new")).andExpect(status().isForbidden());
        mvc.perform(get("/api/bots/registrations/new").secure(true))
                .andExpect(status().isOk())
                .andExpect(
                        content().string(org.hamcrest.Matchers.containsString("BotFather token")));
        mvc.perform(get("/api/bots/registrations/new").header("X-Forwarded-Proto", "https"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/bots/registrations/new").header("X-Forwarded-Proto", "http"))
                .andExpect(status().isForbidden());
        long id = register(9001);
        var selected = text(ACTOR, "/start result_" + id);
        assertThat(selected.text()).contains("ACTIVE", "https://t.me/bot_9001");
        var source = press(ACTOR, button(add, "Copy from My Bots").data());
        var copy = press(ACTOR, button(source, "@bot_9001").data());
        assertThat(button(copy, "Register securely").url()).endsWith("&source=" + id);
        assertThat(press(ACTOR, button(copy, "Main Menu").data()).replyMarkup())
                .isInstanceOf(ReplyKeyboard.class);
        assertThat(mapper.writeValueAsString(copy))
                .contains("inline_keyboard", "callback_data")
                .doesNotContain("callback_data\":null");
        assertThatThrownBy(() -> new InlineButton("x", "é".repeat(33), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void paginatesAndRejectsForeignOrManagedCallbacks() {
        var owner = owners.save(new BotOwner(802, Status.ACTIVE));
        for (int i = 0; i < 6; i++)
            bots.save(
                    new Bot(
                            owner,
                            9100 + i,
                            "owned_" + i,
                            "Test",
                            "mock",
                            BotType.MANAGED,
                            Status.DISABLED,
                            UpdateMode.LONG_POLLING,
                            null));
        long foreign = register(9200);
        var page = text(802, "My Bots");
        assertThat(page.text())
                .contains("@owned_5", "DISABLED", "0 enabled")
                .doesNotContain("owned_0", "bot_9200");
        var next = press(802, button(page, "Next").data());
        assertThat(next.text()).contains("@owned_0").doesNotContain("bot_9200");
        var bot = press(802, button(next, "@owned_0").data());
        assertThat(press(802, button(bot, "Back").data()).text()).contains("Page 2");
        for (String action :
                List.of(
                        "view",
                        "inherit",
                        "rename",
                        "welcome",
                        "stop",
                        "remove",
                        "features",
                        "restart"))
            assertThat(press(802, "m:" + action + ":" + foreign + ":0").text())
                    .contains("unavailable")
                    .doesNotContain("bot_9200");
        assertThat(text(802, "/start result_" + foreign).text()).contains("unavailable");
        var managed = registry.active(foreign).orElseThrow();
        clearInvocations(api);
        messages.callback(
                managed,
                new CallbackQuery(
                        "q",
                        new User(ACTOR, null),
                        message(ACTOR, null),
                        "m:stop:" + foreign + ":0"));
        verify(api, never()).sendMessage(any(), any());
        messages.handle(managed, message(ACTOR, "/mybots"));
        verify(api).sendMessage(eq(managed), argThat(r -> r.text().contains("Unknown command")));
        assertThat(bots.findById(foreign).orElseThrow().getStatus()).isEqualTo(Status.ACTIVE);
    }

    @Test
    void editsFeaturesSettingsAndLifecycleAndConfirmsRemoval() {
        long id = register(9300);
        var selected = text(ACTOR, "/start result_" + id);
        var edit = press(ACTOR, button(selected, "Modify Bot").data());
        assertThat(button(edit, "Edit all settings securely").url())
                .isEqualTo("https://example.org/api/bots/registrations/edit?id=" + id);
        press(ACTOR, button(edit, "Cancel").data());
        text(ACTOR, "ignored");
        assertThat(bots.findById(id).orElseThrow().getDisplayName()).isEqualTo("Test");
        press(ACTOR, button(selected, "Modify Bot").data());
        press(ACTOR, button(edit, "Display name").data());
        assertThat(text(ACTOR, "New name").text()).contains("New name");
        press(ACTOR, button(selected, "Bot Settings").data());
        text(ACTOR, "Hello from my bot");
        var managed = registry.active(id).orElseThrow();
        messages.handle(managed, message(ACTOR, "/start"));
        verify(api).sendMessage(eq(managed), argThat(r -> r.text().equals("Hello from my bot")));
        var toggles = press(ACTOR, button(selected, "Manage Features").data());
        var updated = press(ACTOR, button(toggles, "Disable Help").data());
        assertThat(features.enabled(ACTOR, id)).doesNotContainKey("help");
        press(ACTOR, button(updated, "Enable Help").data());
        assertThat(features.enabled(ACTOR, id)).containsKey("help");
        press(ACTOR, button(selected, "Stop Bot").data());
        assertThat(registry.active(id)).isEmpty();
        press(ACTOR, button(selected, "Start Bot").data());
        assertThat(registry.active(id)).isPresent();
        press(ACTOR, button(selected, "Restart Bot").data());
        assertThat(registry.active(id)).isPresent();
        press(ACTOR, button(selected, "Stop Bot").data());
        var blocked = press(ACTOR, button(selected, "Remove Bot").data());
        press(ACTOR, button(blocked, "Confirm removal").data());
        assertThat(bots.findById(id)).isPresent();
        id = register(9301);
        selected = text(ACTOR, "/start result_" + id);
        press(ACTOR, button(selected, "Stop Bot").data());
        var confirm = press(ACTOR, button(selected, "Remove Bot").data());
        text(ACTOR, "Cancel");
        press(ACTOR, button(confirm, "Confirm removal").data());
        assertThat(bots.findById(id)).isPresent();
        confirm = press(ACTOR, button(selected, "Remove Bot").data());
        press(ACTOR, button(confirm, "Confirm removal").data());
        assertThat(bots.findById(id)).isEmpty();
    }

    @Test
    void publishesManagementCommandsOnlyForMasterAndRejectsNonOwners() {
        when(api.getMe(master.token())).thenReturn(new BotUser(5L, master.username()));
        registry.register(master);
        verify(api)
                .setMyCommands(
                        eq(master),
                        argThat(
                                commands ->
                                        commands.stream()
                                                .anyMatch(c -> c.command().equals("mybots"))));
        long managed = register(9400);
        verify(api)
                .setMyCommands(
                        eq(registry.active(managed).orElseThrow()),
                        argThat(
                                commands ->
                                        commands.stream()
                                                .noneMatch(
                                                        c ->
                                                                c.command().equals("mybots")
                                                                        || c.command()
                                                                                .equals(
                                                                                        "addbot"))));
        assertThat(text(9999, "My Bots").text()).contains("active owner");
        clearInvocations(api);
        messages.handle(
                master,
                new Message(
                        1L, new Chat(ACTOR, "private", null), new User(9999L, null), "My Bots"));
        verify(api, never()).sendMessage(any(), any());
        String fake = "9400:" + UUID.randomUUID();
        assertThat(text(ACTOR, fake).text()).doesNotContain(fake).contains("Revoke");
        verify(api).deleteMessage(master, ACTOR, 1L);
    }

    @Autowired TelegramUpdateDispatcher dispatcher;

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void deniedWebhookReplyFailureIsContainedAndRedacted(CapturedOutput output) {
        when(api.getMe(master.token())).thenReturn(new BotUser(5L, master.username()));
        registry.register(master);
        var queue = new ArrayDeque<Runnable>();
        var webhook = new TelegramWebhookController(registry, dispatcher, queue::add);
        doThrow(
                        new TelegramApiException(
                                "private-response", 400, null, "sendMessage", "chat_not_found"))
                .doNothing()
                .when(api)
                .sendMessage(eq(master), any());
        webhook.receive(null, master.webhookSecret(), new Update(101L, message(9999L, "/start")));
        queue.remove().run();
        assertThat(output.getOut())
                .contains("method=sendMessage status=400 reason=chat_not_found")
                .doesNotContain("private-response");
        webhook.receive(null, master.webhookSecret(), new Update(102L, message(ACTOR, "/start")));
        queue.remove().run();
        assertThat(last(ACTOR).replyMarkup()).isInstanceOf(ReplyKeyboard.class);
        verify(api, times(2)).sendMessage(eq(master), any());
    }

    @Test
    void refreshesManagedCommandsAndKeyboardsAfterCommittedFeatureChanges() {
        long id = register(9500);
        var bot = registry.active(id).orElseThrow();
        var other = registry.active(register(9501)).orElseThrow();
        features.disable(ACTOR, id, "chats");
        features.disable(ACTOR, other.id(), "chats");
        clearInvocations(api);
        features.disable(ACTOR, id, "help");
        verify(api)
                .setMyCommands(
                        eq(bot),
                        argThat(
                                list ->
                                        list.stream()
                                                .map(BotCommand::command)
                                                .toList()
                                                .equals(
                                                        List.of(
                                                                "start", "menu", "back",
                                                                "cancel"))));
        verify(api, never()).setMyCommands(eq(other), any());
        for (String stale : List.of("/help", "Help")) messages.handle(bot, message(ACTOR, stale));
        messages.callback(
                bot, new CallbackQuery("q", new User(ACTOR, null), message(ACTOR, null), "help"));
        verify(api, times(3))
                .sendMessage(
                        eq(bot),
                        argThat(
                                reply ->
                                        reply.text().contains("unavailable")
                                                && reply.replyMarkup() instanceof ReplyKeyboard keys
                                                && keys.keyboard()
                                                        .equals(List.of(List.of("Main Menu")))));
        messages.handle(other, message(ACTOR, "/start"));
        verify(api)
                .sendMessage(
                        eq(other),
                        argThat(
                                reply ->
                                        reply.replyMarkup() instanceof ReplyKeyboard keys
                                                && keys.keyboard()
                                                        .equals(
                                                                List.of(
                                                                        List.of(
                                                                                "Main Menu",
                                                                                "Help")))));
        clearInvocations(api);
        features.enable(ACTOR, id, "help");
        verify(api)
                .setMyCommands(
                        eq(bot),
                        argThat(
                                list ->
                                        list.stream()
                                                .anyMatch(
                                                        command ->
                                                                command.command().equals("help"))));
        messages.handle(bot, message(ACTOR, "/start"));
        verify(api)
                .sendMessage(
                        eq(bot),
                        argThat(
                                reply ->
                                        reply.replyMarkup() instanceof ReplyKeyboard keys
                                                && keys.keyboard()
                                                        .equals(
                                                                List.of(
                                                                        List.of(
                                                                                "Main Menu",
                                                                                "Help")))));
        features.disable(ACTOR, id, "welcome");
        features.disable(ACTOR, id, "help");
        messages.handle(bot, message(ACTOR, "/start"));
        verify(api)
                .sendMessage(
                        eq(bot), argThat(reply -> reply.replyMarkup() instanceof RemoveKeyboard));
        verify(api).setMyCommands(bot, List.of());
    }

    @Autowired BotUserRepository users;
    @Autowired ConversationRepository conversations;
    @Autowired ConversationService chats;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private long activeChat(BotUserId owner) {
        return users.findById(owner).orElseThrow().getActiveConversationId();
    }

    @Test
    void sameTelegramUserHasIsolatedStateHistoryPreferencesAndUpdateIds() throws Exception {
        var first = registry.active(register(9600)).orElseThrow();
        var second = registry.active(register(9601)).orElseThrow();
        var a = new BotUserId(first.id(), ACTOR);
        var b = new BotUserId(second.id(), ACTOR);
        var update = new Update(222L, message(ACTOR, "First private note"));
        dispatcher.dispatch(first, update);
        dispatcher.dispatch(first, update);
        dispatcher.dispatch(second, new Update(222L, message(ACTOR, "Second private note")));
        var firstId = activeChat(a);
        var secondId = activeChat(b);
        assertThat(firstId).isNotEqualTo(secondId);
        assertThat(chats.history(a, firstId, 0))
                .extracting(ConversationRepository.Entry::getBody)
                .containsExactly("First private note");
        assertThat(chats.history(b, secondId, 0))
                .extracting(ConversationRepository.Entry::getBody)
                .containsExactly("Second private note");
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from bot_updates where bot_id in (?,?) and update_id=222",
                                Long.class,
                                a.botId(),
                                b.botId()))
                .isEqualTo(2);
        messages.handle(first, message(ACTOR, "/language es"));
        assertThat(users.findById(a).orElseThrow().getLanguage()).isEqualTo("es");
        assertThat(users.findById(b).orElseThrow().getLanguage()).isNull();
        messages.handle(first, message(ACTOR, "Help"));
        messages.handle(second, message(ACTOR, "Clear Chat"));
        assertThat(conversations.findByOwnerAndId(a, firstId).orElseThrow().getSelectedFeature())
                .isEqualTo("help");
        assertThat(conversations.findByOwnerAndId(b, secondId).orElseThrow().getPendingAction())
                .isEqualTo("clear");
        assertThat(conversations.findByOwnerAndId(a, firstId).orElseThrow().getPendingAction())
                .isNull();
        messages.handle(first, message(ACTOR, "New Chat"));
        assertThat(activeChat(a)).isNotEqualTo(firstId);
        assertThat(activeChat(b)).isEqualTo(secondId);
        assertThat(chats.list(a, 0)).hasSize(2);
        assertThat(chats.list(b, 0)).hasSize(1);
        messages.callback(
                first,
                new CallbackQuery(
                        "sel",
                        new User(ACTOR, null),
                        message(ACTOR, null),
                        "chats:select:" + firstId));
        assertThat(activeChat(a)).isEqualTo(firstId);
        verify(api)
                .sendMessage(
                        eq(first), argThat(reply -> reply.text().contains("First private note")));
        features.disable(ACTOR, first.id(), "chats");
        messages.handle(first, message(ACTOR, "Hidden content"));
        messages.callback(
                first,
                new CallbackQuery(
                        "stale",
                        new User(ACTOR, null),
                        message(ACTOR, null),
                        "chats:select:" + firstId));
        assertThat(chats.history(a, firstId, 0)).hasSize(1);
        features.enable(ACTOR, first.id(), "chats");
        messages.handle(second, message(ACTOR, "Cancel"));
        assertThatThrownBy(() -> chats.confirmRemoval(b, secondId, "clear"))
                .isInstanceOf(SecurityException.class);
        assertThat(chats.history(b, secondId, 0)).hasSize(1);
    }

    @Test
    void guardsConversationReadsWritesAndDeletesByBothOwnerKeys() {
        var first = registry.active(register(9602)).orElseThrow();
        var second = registry.active(register(9603)).orElseThrow();
        var owner = new BotUserId(first.id(), ACTOR);
        var otherBot = new BotUserId(second.id(), ACTOR);
        var otherUser = new BotUserId(first.id(), ACTOR + 1);
        messages.handle(first, message(ACTOR, "Confidential"));
        messages.handle(second, message(ACTOR, "Other bot"));
        messages.handle(first, message(ACTOR + 1, "Other user"));
        long target = activeChat(owner);
        for (var stranger : List.of(otherBot, otherUser)) {
            long original = activeChat(stranger);
            assertThatThrownBy(() -> chats.select(stranger, target))
                    .isInstanceOf(SecurityException.class);
            assertThatThrownBy(() -> chats.history(stranger, target, 0))
                    .isInstanceOf(SecurityException.class);
            chats.requestRemoval(stranger, "delete");
            assertThatThrownBy(() -> chats.confirmRemoval(stranger, target, "delete"))
                    .isInstanceOf(SecurityException.class);
            assertThatThrownBy(() -> chats.confirmRemoval(stranger, target, "clear"))
                    .isInstanceOf(SecurityException.class);
            assertThat(activeChat(stranger)).isEqualTo(original);
            assertThatThrownBy(
                            () ->
                                    jdbc.update(
                                            "insert into conversation_messages(bot_id,telegram_user_id,conversation_id,body) values (?,?,?,'wrong')",
                                            stranger.botId(),
                                            stranger.telegramUserId(),
                                            target))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(
                            () ->
                                    jdbc.update(
                                            "update bot_users set active_conversation_id=? where bot_id=? and telegram_user_id=?",
                                            target,
                                            stranger.botId(),
                                            stranger.telegramUserId()))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
        clearInvocations(api);
        messages.callback(
                second,
                new CallbackQuery(
                        "bad",
                        new User(ACTOR, null),
                        message(ACTOR, null),
                        "chats:select:" + target));
        verify(api)
                .sendMessage(
                        eq(second),
                        argThat(
                                reply ->
                                        reply.text().contains("unavailable")
                                                && !reply.text().contains("Confidential")));
        assertThat(chats.history(owner, target, 0)).hasSize(1);
        chats.requestRemoval(owner, "clear");
        chats.confirmRemoval(owner, target, "clear");
        assertThat(chats.history(owner, target, 0)).isEmpty();
        assertThat(activeChat(owner)).isEqualTo(target);
        chats.append(owner, message(ACTOR, "New content"));
        chats.requestRemoval(owner, "delete");
        chats.confirmRemoval(owner, target, "delete");
        assertThat(chats.list(owner, 0)).isEmpty();
        assertThat(users.findById(owner).orElseThrow().getActiveConversationId()).isNull();
        assertThat(chats.history(otherBot, activeChat(otherBot), 0)).hasSize(1);
    }

    @Test
    void storesTelegramMediaAndSerializesConcurrentFirstMessages() throws Exception {
        var bot = registry.active(register(9604)).orElseThrow();
        var owner = new BotUserId(bot.id(), ACTOR);
        var photo =
                mapper.readValue(
                        """
            {"message_id":6,"from":{"id":801},"chat":{"id":801,"type":"private"},"caption":"My picture",
             "photo":[{"file_id":"p1","file_unique_id":"unique-p","width":100,"height":80,"file_size":305}]}
            """,
                        Message.class);
        var document =
                mapper.readValue(
                        """
            {"message_id":7,"from":{"id":801},"chat":{"id":801,"type":"private"},
             "document":{"file_id":"d1","file_unique_id":"unique-d","file_name":"note.pdf","mime_type":"application/pdf","file_size":450}}
            """,
                        Message.class);
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (var item : List.of(photo, document)) {
                tasks.add(
                        workers.submit(
                                () -> {
                                    start.await();
                                    dispatcher.dispatch(bot, new Update(item.messageId(), item));
                                    return null;
                                }));
            }
            start.countDown();
            for (var task : tasks) task.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertThat(chats.list(owner, 0)).hasSize(1);
        var entries = chats.history(owner, activeChat(owner), 0);
        assertThat(entries).hasSize(2);
        for (var entry : entries) {
            var media = mapper.readTree(entry.getMedia());
            if (entry.getMessageId() == 6) {
                assertThat(entry.getBody()).isEqualTo("My picture");
                assertThat(media.at("/photo/0/file_unique_id").asText()).isEqualTo("unique-p");
            } else {
                assertThat(media.at("/document/file_name").asText()).isEqualTo("note.pdf");
                assertThat(media.at("/document/file_size").asLong()).isEqualTo(450);
            }
        }
    }
}

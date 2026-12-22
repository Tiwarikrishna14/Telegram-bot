package com.smartai.telegrambot;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.smartai.telegrambot.config.TelegramBotMode;
import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.FeatureConversations;
import com.smartai.telegrambot.feature.FeatureRegistry;
import com.smartai.telegrambot.handler.*;
import com.smartai.telegrambot.persistence.*;
import com.smartai.telegrambot.persistence.BotUser;
import com.smartai.telegrambot.receiver.TelegramPollingReceiver;
import com.smartai.telegrambot.service.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "telegram.bot.token=")
@ActiveProfiles("database")
class BotPersistenceTest {
    static EmbeddedPostgres db;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws IOException {
        db = EmbeddedPostgres.builder().start();
        String key = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
        registry.add("bot.encryption.key", () -> key);
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.datasource.url", () -> db.getJdbcUrl("postgres", "postgres"));
    }

    @AfterAll
    static void stop() throws IOException {
        db.close();
    }

    @Autowired BotOwnerRepository owners;
    @Autowired BotRepository bots;
    @Autowired BotUserRepository users;
    @Autowired BotSettingsRepository settings;
    @Autowired FeatureRepository features;
    @Autowired BotFeatureRepository assignments;
    @Autowired JdbcTemplate jdbc;
    @Autowired Flyway flyway;
    @Autowired FeatureRegistry registryFeatures;
    @Autowired BotFeatureService featureService;

    @Test
    @Transactional
    void bootstrapIsIdempotentAndHonorsDisabledRows() {
        var properties = new TelegramProperties();
        properties.setToken("bootstrap");
        properties.setOwnerId(501L);
        properties.setMode(TelegramBotMode.WEBHOOK);
        properties.getWebhook().setUrl("https://example.org/api/telegram/webhook");
        properties.getWebhook().setSecretToken("test_secret");
        var api =
                mock(
                        TelegramApiService.class,
                        withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        when(api.getWebhookInfo(any())).thenReturn(new WebhookInfo(""));
        when(api.getMe("bootstrap"))
                .thenReturn(new com.smartai.telegrambot.dto.TelegramDtos.BotUser(502L, "legacy"));
        var registry =
                new BotRegistry(
                        api,
                        mock(
                                TelegramPollingReceiver.class,
                                withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS)),
                        properties,
                        registryFeatures);
        var initializer =
                new TelegramBotInitializer(
                        api, properties, registry, Optional.of(bots), Optional.of(owners));
        initializer.refresh();
        initializer.refresh();
        var stored = bots.findByTelegramBotId(502).orElseThrow();
        assertThat(stored.getOwner().getTelegramUserId()).isEqualTo(501L);
        assertThat(registry.legacy().orElseThrow().id()).isEqualTo(stored.getId());
        verify(api).setWebhook(registry.legacy().orElseThrow(), properties.getWebhook().getUrl());
        properties.setToken("replacement");
        when(api.getMe("replacement"))
                .thenReturn(new com.smartai.telegrambot.dto.TelegramDtos.BotUser(502L, "legacy"));
        properties.setOwnerId(999L);
        initializer.refresh();
        assertThat(stored.getToken()).isEqualTo("bootstrap");
        properties.setOwnerId(501L);
        initializer.refresh();
        assertThat(bots.findById(stored.getId()).orElseThrow().getToken()).isEqualTo("replacement");
        assertThat(registry.legacy().orElseThrow().token()).isEqualTo("replacement");
        stored.setStatus(Status.DISABLED);
        bots.save(stored);
        initializer.refresh();
        assertThat(registry.find(stored.getId())).isPresent();
        assertThat(registry.active(stored.getId())).isEmpty();
        var managed =
                bots.save(
                        new Bot(
                                stored.getOwner(),
                                503L,
                                "managed",
                                "Managed",
                                "managed-token",
                                BotType.MANAGED,
                                Status.ACTIVE,
                                UpdateMode.WEBHOOK,
                                "managed_secret"));
        properties.setToken("other");
        when(api.getMe("other"))
                .thenReturn(new com.smartai.telegrambot.dto.TelegramDtos.BotUser(503L, "managed"));
        when(api.getMe("managed-token"))
                .thenReturn(new com.smartai.telegrambot.dto.TelegramDtos.BotUser(503L, "managed"));
        initializer.refresh();
        assertThat(registry.active(managed.getId()).orElseThrow().token())
                .isEqualTo("managed-token");
        assertThat(registry.legacy()).isEmpty();
        registry.close();
    }

    @Test
    void upgradesPopulatedV1WithoutChangingExistingRows() {
        var source = jdbc.getDataSource();
        var config = Flyway.configure().dataSource(source).schemas("upgrade_test");
        config.target("1").load().migrate();
        jdbc.update(
                """
                insert into upgrade_test.bot_owners
                    (telegram_user_id, status, created_at, updated_at)
                values (401, 'ACTIVE', '2020-01-01 UTC', '2020-01-01 UTC')
                """);
        jdbc.update(
                """
            insert into upgrade_test.bots(owner_id,telegram_bot_id,username,display_name,encrypted_token,bot_type,status,update_mode)
            values (1,402,'legacy','Legacy',decode(repeat('ab',40),'hex'),'MANAGED','DISABLED','LONG_POLLING')
            """);
        jdbc.update("insert into upgrade_test.bot_users(bot_id,telegram_user_id) values(1,403)");
        jdbc.update(
                "insert into upgrade_test.bot_settings(bot_id,welcome_message) values(1,'Hello')");
        jdbc.update(
                "insert into upgrade_test.features(feature_code,display_name,status) values('help','Help','ACTIVE')");
        jdbc.update(
                "insert into upgrade_test.bot_features(bot_id,feature_id,enabled) values(1,1,false)");
        String records =
                """
            select b.telegram_bot_id, b.status, encode(b.encrypted_token,'hex') as ciphertext, u.telegram_user_id,
                   s.welcome_message, f.enabled
            from upgrade_test.bots b join upgrade_test.bot_users u on b.id=u.bot_id
            join upgrade_test.bot_settings s on s.bot_id=b.id join upgrade_test.bot_features f on f.bot_id=b.id
            """;
        var before = jdbc.queryForMap(records);
        String query = "select * from upgrade_test.bot_owners";
        var original = jdbc.queryForMap(query);

        var latest = Flyway.configure().dataSource(source).schemas("upgrade_test").load();
        latest.migrate();
        latest.validate();
        assertThat(jdbc.queryForMap(query)).isEqualTo(original);
        assertThat(jdbc.queryForMap(records)).isEqualTo(before);
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update upgrade_test.bots set status='ACTIVE',update_mode='WEBHOOK' where id=1"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("update upgrade_test.bot_owners set status = 'DISABLED'");
        assertThat(
                        jdbc.queryForObject(
                                "select updated_at > created_at from upgrade_test.bot_owners",
                                Boolean.class))
                .isTrue();
    }

    @Test
    void isolatesUsersSettingsAndAssignments() {
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        var owner = owners.save(new BotOwner(101, Status.ACTIVE));
        var first =
                bots.save(
                        new Bot(
                                owner,
                                201,
                                "first",
                                "First",
                                "sample-token",
                                BotType.MASTER,
                                Status.ACTIVE,
                                UpdateMode.WEBHOOK,
                                "sample-secret"));
        var second =
                bots.save(
                        new Bot(
                                owner,
                                202,
                                "second",
                                "Second",
                                "sample-token",
                                BotType.MANAGED,
                                Status.ACTIVE,
                                UpdateMode.LONG_POLLING,
                                null));
        var loaded = bots.findByTelegramBotId(201).orElseThrow();
        assertThat(loaded.getToken()).isEqualTo("sample-token");
        assertThat(loaded.getWebhookSecret()).isEqualTo("sample-secret");
        var tokens = jdbc.queryForList("select encrypted_token from bots", byte[].class);
        assertThat(tokens.get(0)).isNotEqualTo(tokens.get(1));
        for (byte[] token : tokens) {
            assertThat(new String(token, StandardCharsets.UTF_8)).doesNotContain("sample-token");
        }
        var secret =
                jdbc.queryForObject(
                        "select webhook_secret from bots where telegram_bot_id=201", byte[].class);
        assertThat(new String(secret, StandardCharsets.UTF_8)).doesNotContain("sample-secret");

        users.save(new BotUser(new BotUserId(first.getId(), 301)));
        users.save(new BotUser(new BotUserId(second.getId(), 301)));
        assertThat(users.findById(new BotUserId(first.getId(), 301))).isPresent();
        assertThat(users.findById(new BotUserId(second.getId(), 301))).isPresent();
        var keyboard = JsonNodeFactory.instance.objectNode().put("compact", true);
        settings.save(new BotSettings(first.getId(), "Hello", "en", "Example", keyboard));
        assertThat(settings.findById(first.getId()).orElseThrow().getKeyboardPreferences())
                .isEqualTo(keyboard);
        assertThat(settings.findById(second.getId())).isEmpty();
        var feature = features.save(new Feature("demo", "Demo", null, Status.ACTIVE));
        assignments.save(new BotFeature(new BotFeatureId(first.getId(), feature.getId()), true));
        assertThat(assignments.findByIdBotId(first.getId())).hasSize(1);
        assertThat(assignments.findByIdBotId(second.getId())).isEmpty();

        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "insert into bot_users(bot_id,telegram_user_id) values (?,301)",
                                        first.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "insert into bot_users(bot_id,telegram_user_id) values (-1,301)"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "insert into bot_features(bot_id,feature_id) values (?,?)",
                                        first.getId(),
                                        feature.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update bots set telegram_bot_id=201 where telegram_bot_id=202"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(
                        () -> features.save(new Feature("demo", "Duplicate", null, Status.ACTIVE)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Bot createBot(BotOwner owner, long id, BotType type) {
        var bot =
                bots.save(
                        new Bot(
                                owner,
                                id,
                                "example",
                                "Example",
                                "token-" + id,
                                type,
                                Status.ACTIVE,
                                UpdateMode.LONG_POLLING,
                                null));
        registryFeatures.assignDefaults(bot.getId());
        return bot;
    }

    @Test
    @Transactional
    void syncAndDefaultsPreserveDisabledFeatures() {
        featureService.synchronize();
        featureService.synchronize();
        assertThat(featureService.available())
                .extracting(Feature::getFeatureCode)
                .containsExactlyInAnyOrder("welcome", "help", "chats", "group_search");
        var bot = createBot(owners.save(new BotOwner(701, Status.ACTIVE)), 702, BotType.MANAGED);
        long id = bot.getId();
        assertThat(featureService.enabled(701, id)).containsOnlyKeys("welcome", "help", "chats");
        featureService.disable(701, id, "help");
        registryFeatures.assignDefaults(id);
        assertThat(featureService.enabled(701, id)).containsOnlyKeys("welcome", "chats");
        featureService.enable(701, id, "help");
        assertThat(featureService.enabled(701, id)).containsKey("help");
        var help = features.findByFeatureCode("help").orElseThrow();
        help.setStatus(Status.DISABLED);
        featureService.synchronize();
        assertThat(featureService.enabled(701, id)).doesNotContainKey("help");
    }

    @Test
    @Transactional
    void rejectsDisabledFeaturesOnEveryRouteAndAppliesSettingsImmediately() {
        var bot = createBot(owners.save(new BotOwner(711, Status.ACTIVE)), 712, BotType.MANAGED);
        long id = bot.getId();
        var context =
                new BotContext(
                        id,
                        712,
                        "example",
                        BotType.MANAGED,
                        UpdateMode.LONG_POLLING,
                        "test",
                        null,
                        true,
                        false);
        var api =
                mock(
                        TelegramApiService.class,
                        withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        var state = new FeatureConversations();
        var keyboard = new TelegramKeyboardService(Optional.empty(), state);
        var routing =
                new FeatureRegistry(
                        List.of(new CommandHandler(api, keyboard)), Optional.of(assignments));
        var handler = new TelegramMessageHandler(routing, api, keyboard, state, Optional.empty());
        var message = new Message(1L, new Chat(33L, "private", null), new User(33L, null), "/help");
        featureService.updateConfiguration(711, id, "help", false);
        state.awaitReply(id, 33, 33, "help");
        featureService.disable(711, id, "help");
        handler.handle(context, new Message(2L, message.chat(), message.from(), "next"));
        handler.handle(context, message);
        handler.callback(context, new CallbackQuery("q", message.from(), message, "help"));
        verify(api, times(3))
                .sendMessage(
                        context,
                        new SendMessageRequest(
                                33L, "This feature is unavailable.", new RemoveKeyboard(true)));
        verify(api).answerCallbackQuery(context, "q");
        verifyNoMoreInteractions(api);
        featureService.enable(711, id, "help");
        handler.handle(context, message);
        verify(api)
                .sendMessage(
                        context,
                        new SendMessageRequest(
                                33L,
                                "Choose an available action below. Use Back or Cancel to leave a conversation.",
                                new RemoveKeyboard(true)));
    }

    @Test
    @Transactional
    void copiesOnlyEnabledSettingsToAnOwnedManagedBot() {
        var owner = owners.save(new BotOwner(721, Status.ACTIVE));
        var source = createBot(owner, 722, BotType.MANAGED);
        var master = createBot(owner, 727, BotType.MASTER);
        var target = createBot(owner, 723, BotType.MANAGED);
        var other = createBot(owners.save(new BotOwner(724, Status.ACTIVE)), 725, BotType.MANAGED);
        featureService.disable(721, source.getId(), "welcome");
        featureService.disable(721, target.getId(), "help");
        featureService.updateConfiguration(721, source.getId(), "help", false);
        settings.save(new BotSettings(source.getId(), "private", "en", null, null));
        users.save(new BotUser(new BotUserId(source.getId(), 726)));
        featureService.copyEnabled(721, source.getId(), target.getId());
        var enabled = featureService.enabled(721, target.getId());
        assertThat(enabled).containsOnlyKeys("help", "welcome", "chats");
        assertThat(enabled.get("help").showKeyboard()).isFalse();
        assertThat(settings.findById(target.getId())).isEmpty();
        assertThat(users.findById(new BotUserId(target.getId(), 726))).isEmpty();
        assertThat(bots.findById(target.getId()).orElseThrow().getToken()).isEqualTo("token-723");
        assertThatThrownBy(() -> featureService.copyEnabled(721, other.getId(), target.getId()))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> featureService.copyEnabled(721, source.getId(), other.getId()))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> featureService.copyEnabled(721, target.getId(), master.getId()))
                .isInstanceOf(SecurityException.class);
    }
}

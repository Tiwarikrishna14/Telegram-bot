package com.smartai.telegrambot;

import static com.smartai.telegrambot.service.BotEditService.Field.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartai.telegrambot.dto.TelegramDtos.BotCommand;
import com.smartai.telegrambot.dto.TelegramDtos.BotUser;
import com.smartai.telegrambot.dto.TelegramDtos.ReplyKeyboard;
import com.smartai.telegrambot.dto.TelegramDtos.WebhookInfo;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchSettings;
import com.smartai.telegrambot.persistence.*;
import com.smartai.telegrambot.service.*;
import com.smartai.telegrambot.service.BotEditService.Edit;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@SpringBootTest(
        properties = {
            "telegram.bot.token=",
            "telegram.bot.webhook.url=https://example.org/api/telegram/webhook"
        })
@ActiveProfiles("database")
@AutoConfigureMockMvc
class BotRegistrationTest {
    private static final String KEY = UUID.randomUUID().toString();
    private static final String PATH = "/api/bots/registrations";

    @TestConfiguration
    static class Config {
        @Bean(destroyMethod = "close")
        EmbeddedPostgres postgres() throws IOException {
            return EmbeddedPostgres.builder().start();
        }

        @Bean
        DataSource dataSource(EmbeddedPostgres db) {
            return db.getPostgresDatabase();
        }

        @Bean
        @Primary
        TelegramApiService fakeTelegram() {
            return mock(
                    TelegramApiService.class,
                    withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) throws Exception {
        String encryptionKey =
                Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
        String hash =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(KEY.getBytes(StandardCharsets.UTF_8)));
        properties.add("bot.registration.keys", () -> "801:" + hash);
        properties.add("bot.encryption.key", () -> encryptionKey);
    }

    @Autowired MockMvc mvc;
    @Autowired BotRegistrationService service;
    @Autowired TelegramApiService api;
    @Autowired BotRepository bots;
    @Autowired BotSettingsRepository settings;
    @Autowired BotOwnerRepository owners;
    @Autowired BotRegistry registry;
    @Autowired BotFeatureService features;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void setup() {
        reset(api);
        owners.findByTelegramUserId(801)
                .orElseGet(() -> owners.save(new BotOwner(801, Status.ACTIVE)));
        when(api.getWebhookInfo(any())).thenReturn(new WebhookInfo(""));
    }

    private String token(long id) {
        String token = id + ":" + UUID.randomUUID();
        when(api.getMe(token)).thenReturn(new BotUser(id, "test_bot", "Test bot"));
        return token;
    }

    private ResultActions postRegistration(String token, String mode, String confirmation)
            throws Exception {
        var body =
                mapper.createObjectNode()
                        .put("token", token)
                        .put("updateMode", mode)
                        .put("confirmWebhookTakeover", confirmation);
        return mvc.perform(
                        post(PATH)
                                .secure(true)
                                .header("Authorization", "Bearer " + KEY)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body.toString()))
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getContentAsString())
                                        .doesNotContain(token, KEY));
    }

    @Test
    void authenticatesOwnerAndRequiresTls() throws Exception {
        String body = "{\"token\":\"sensitive\",\"updateMode\":\"WEBHOOK\"}";
        mvc.perform(
                        post(PATH)
                                .header("X-Forwarded-Proto", "https")
                                .header("Authorization", "Bearer " + KEY)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(PATH).secure(true).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(
                        post(PATH)
                                .secure(true)
                                .header("Authorization", "Bearer invalid")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isUnauthorized());
        verify(api, never()).getMe(any());
    }

    @Test
    void registersOnceWithEncryptedSecretsAndDefaults() throws Exception {
        String token = token(802);
        var response =
                postRegistration(token, "WEBHOOK", null)
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var stored = bots.findByTelegramBotId(802).orElseThrow();
        var context = registry.active(stored.getId()).orElseThrow();
        assertThat(response).contains("Test bot", "ACTIVE").doesNotContain(context.webhookSecret());
        assertThat(stored.getToken()).isEqualTo(token);
        assertThat(context.webhookSecret()).hasSize(64);
        assertThat(settings.findById(stored.getId())).isPresent();
        assertThat(features.enabled(801, stored.getId()))
                .containsOnlyKeys("welcome", "help", "chats");
        var encrypted =
                jdbc.queryForObject(
                        "select encrypted_token from bots where id=?",
                        byte[].class,
                        stored.getId());
        assertThat(new String(encrypted, StandardCharsets.UTF_8)).doesNotContain(token);
        postRegistration(token, "WEBHOOK", null).andExpect(status().isOk());
        verify(api)
                .setWebhook(context, "https://example.org/api/telegram/webhook/" + stored.getId());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from bots where telegram_bot_id=802", Long.class))
                .isOne();
    }

    @Test
    void requiresConfirmationBoundToCurrentWebhookBeforePolling() throws Exception {
        String token = token(803);
        when(api.getWebhookInfo(any())).thenReturn(new WebhookInfo("https://other.example/old"));
        var response =
                postRegistration(token, "LONG_POLLING", null)
                        .andExpect(status().isConflict())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String confirmation = mapper.readTree(response).get("fingerprint").asText();
        assertThat(response).doesNotContain("other.example");
        when(api.getWebhookInfo(any()))
                .thenReturn(new WebhookInfo("https://other.example/changed"));
        response =
                postRegistration(token, "LONG_POLLING", confirmation)
                        .andExpect(status().isConflict())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        verify(api, never()).deleteWebhook(any());
        verify(api, never()).setMyCommands(any(), any());
        postRegistration(
                        token,
                        "LONG_POLLING",
                        mapper.readTree(response).get("fingerprint").asText())
                .andExpect(status().isOk());
        var bot = bots.findByTelegramBotId(803).orElseThrow();
        verify(api).deleteWebhook(registry.active(bot.getId()).orElseThrow());
        verify(api, never()).setWebhook(any(), any());
    }

    @Test
    void rollsBackUnauthorizedCopyAndRejectsOtherOwners() {
        var owner = owners.save(new BotOwner(804, Status.ACTIVE));
        var other =
                bots.save(
                        new Bot(
                                owner,
                                805,
                                "source",
                                "Source",
                                "test",
                                BotType.MANAGED,
                                Status.ACTIVE,
                                UpdateMode.WEBHOOK,
                                "other_secret"));
        var request =
                new BotRegistrationService.Request(
                        token(806), UpdateMode.WEBHOOK, other.getId(), null);
        assertThatThrownBy(() -> service.register(801, request))
                .isInstanceOf(SecurityException.class);
        assertThat(bots.findByTelegramBotId(806)).isEmpty();
        assertThatThrownBy(
                        () ->
                                service.register(
                                        801,
                                        new BotRegistrationService.Request(
                                                token(805), UpdateMode.WEBHOOK, null, null)))
                .isInstanceOf(BotRegistrationService.Conflict.class);
        verify(api, never()).setWebhook(any(), any());
    }

    @Test
    void retriesFailureWithoutDuplicatingRowsOrLeakingTokens() throws Exception {
        String token = token(807);
        doAnswer(
                        call -> {
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isFalse();
                            assertThat(bots.findByTelegramBotId(807).orElseThrow().getStatus())
                                    .isEqualTo(Status.PENDING);
                            throw new TelegramApiException(token, 503, null);
                        })
                .doNothing()
                .when(api)
                .setWebhook(any(), any());
        postRegistration(token, "WEBHOOK", null).andExpect(status().isBadGateway());
        var failed = bots.findByTelegramBotId(807).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(Status.FAILED);
        assertThat(registry.active(failed.getId())).isEmpty();
        postRegistration(token, "WEBHOOK", null).andExpect(status().isOk());
        assertThat(bots.findById(failed.getId()).orElseThrow().getStatus())
                .isEqualTo(Status.ACTIVE);
        assertThat(registry.active(failed.getId())).isPresent();
    }

    @Test
    void invalidTokenDoesNotCreateRows() throws Exception {
        String token = token(808);
        when(api.getMe(token)).thenThrow(new TelegramApiException(token, 401, null));
        postRegistration(token, "WEBHOOK", null).andExpect(status().isBadRequest());
        assertThat(bots.findByTelegramBotId(808)).isEmpty();
    }

    @Test
    void copiesFeaturePreferencesWithoutReenablingDisabledDefaults() {
        var source =
                service.register(
                        801,
                        new BotRegistrationService.Request(
                                token(810), UpdateMode.WEBHOOK, null, null));
        features.disable(801, source.botId(), "help");
        features.updateConfiguration(801, source.botId(), "welcome", false);
        var target =
                service.register(
                        801,
                        new BotRegistrationService.Request(
                                token(811), UpdateMode.WEBHOOK, source.botId(), null));
        var enabled = features.enabled(801, target.botId());
        assertThat(enabled).containsOnlyKeys("welcome", "chats");
        assertThat(enabled.get("welcome").showKeyboard()).isFalse();
        assertThat(registry.active(target.botId()).orElseThrow().webhookSecret())
                .isNotEqualTo(registry.active(source.botId()).orElseThrow().webhookSecret());
    }

    @Test
    void switchingAnActiveWebhookRequiresConfirmationAndKeepsItsId() throws Exception {
        String token = token(812);
        var result =
                service.register(
                        801,
                        new BotRegistrationService.Request(token, UpdateMode.WEBHOOK, null, null));
        when(api.getWebhookInfo(any()))
                .thenReturn(
                        new WebhookInfo(
                                "https://example.org/api/telegram/webhook/" + result.botId()));
        String response =
                postRegistration(token, "LONG_POLLING", null)
                        .andExpect(status().isConflict())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(registry.active(result.botId()).orElseThrow().mode())
                .isEqualTo(UpdateMode.WEBHOOK);
        verify(api, never()).deleteWebhook(any());
        postRegistration(
                        token,
                        "LONG_POLLING",
                        mapper.readTree(response).get("fingerprint").asText())
                .andExpect(status().isOk());
        var current = registry.active(result.botId()).orElseThrow();
        verify(api).deleteWebhook(current);
        assertThat(current.mode()).isEqualTo(UpdateMode.LONG_POLLING);
        assertThat(current.webhookSecret()).isNull();
    }

    @Test
    void existingWebhookBlocksReplacementAndChangedModeInvalidatesConfirmation() throws Exception {
        String token = token(813);
        when(api.getWebhookInfo(any())).thenReturn(new WebhookInfo("https://old.example/path"));
        String response =
                postRegistration(token, "WEBHOOK", null)
                        .andExpect(status().isConflict())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String fingerprint = mapper.readTree(response).get("fingerprint").asText();
        postRegistration(token, "LONG_POLLING", fingerprint).andExpect(status().isConflict());
        verify(api, never()).setWebhook(any(), any());
        verify(api, never()).deleteWebhook(any());
        postRegistration(token, "WEBHOOK", fingerprint).andExpect(status().isOk());
        verify(api).setWebhook(any(), any());
    }

    @Autowired BotEditService edits;
    @Autowired TelegramKeyboardService keyboard;

    private long managed(long telegramId) {
        return service.register(
                        801,
                        new BotRegistrationService.Request(
                                token(telegramId), UpdateMode.WEBHOOK, null, null))
                .botId();
    }

    @Test
    void editorRequiresHttpsOwnerAndMatchingIdentity() throws Exception {
        long id = managed(6101);
        String path = PATH + "/" + id;
        mvc.perform(get(PATH + "/edit").secure(true)).andExpect(status().isOk());
        mvc.perform(get(path).secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", "Bearer " + KEY))
                .andExpect(status().isForbidden());
        assertThatThrownBy(() -> edits.view(802, id)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> edits.apply(802, id, new Edit(NAME, "Other")))
                .isInstanceOf(SecurityException.class);
        var previous = registry.active(id).orElseThrow();
        assertThatThrownBy(
                        () ->
                                edits.apply(
                                        801,
                                        id,
                                        new Edit(TOKEN, token(6102), null, null, true, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(registry.active(id)).contains(previous);
        String replacement = token(6101);
        var response =
                mvc.perform(
                                post(path)
                                        .secure(true)
                                        .header("Authorization", "Bearer " + KEY)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                mapper.writeValueAsBytes(
                                                        Map.of(
                                                                "field",
                                                                "TOKEN",
                                                                "confirmed",
                                                                true,
                                                                "value",
                                                                replacement))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(response)
                .contains("test_bot")
                .doesNotContain(previous.token(), replacement, previous.webhookSecret(), KEY);
        assertThat(bots.findById(id).orElseThrow().getToken()).isEqualTo(replacement);
        assertThat(registry.active(id).orElseThrow().token()).isEqualTo(replacement);
        assertThat(registry.active(id).orElseThrow().webhookSecret())
                .isNotEqualTo(previous.webhookSecret());
        var encrypted =
                jdbc.queryForObject(
                        "select encrypted_token from bots where id=?", byte[].class, id);
        assertThat(new String(encrypted, StandardCharsets.UTF_8)).doesNotContain(replacement);
    }

    @Test
    void editsProfileAndPreferencesAndRetriesAfterPartialFailure() {
        long id = managed(6103);
        var context = registry.active(id).orElseThrow();
        edits.apply(801, id, new Edit(NAME, "My bot"));
        verify(api).setMyName(context, "My bot");
        edits.apply(801, id, new Edit(SHORT_DESCRIPTION, "Brief"));
        verify(api).setMyShortDescription(context, "Brief");
        assertThatThrownBy(() -> edits.apply(801, id, new Edit(DESCRIPTION, "x".repeat(513))))
                .isInstanceOf(IllegalArgumentException.class);
        doThrow(new TelegramApiException("temporary failure", 503, null))
                .doNothing()
                .when(api)
                .setMyDescription(context, "Full description");
        var description = new Edit(DESCRIPTION, "Full description");
        assertThatThrownBy(() -> edits.apply(801, id, description))
                .isInstanceOf(BotEditService.SyncFailed.class);
        assertThat(edits.view(801, id).description()).isEqualTo(description.value());
        edits.apply(801, id, description);
        verify(api, times(2)).setMyDescription(context, description.value());
        edits.apply(801, id, new Edit(KEYBOARD, "once"));
        edits.apply(801, id, new Edit(LANGUAGE, "es"));
        edits.apply(801, id, new Edit(WELCOME, "Hola"));
        var markup = (ReplyKeyboard) keyboard.mainKeyboard(context, List.of("Help"));
        assertThat(markup.oneTimeKeyboard()).isTrue();
        assertThat(markup.inputFieldPlaceholder()).startsWith("Elige");
        assertThat(edits.view(801, id).welcome()).isEqualTo("Hola");
        assertThatThrownBy(() -> edits.apply(801, id, new Edit(COMMANDS, "unknown bad")))
                .isInstanceOf(IllegalArgumentException.class);
        edits.apply(801, id, new Edit(COMMANDS, "help Ayuda"));
        var commands = List.of(new BotCommand("help", "Ayuda"));
        verify(api).setMyCommands(context, commands);
        assertThat(edits.view(801, id).commands()).isEqualTo(commands);
        edits.apply(801, id, new Edit(DISABLE, "help"));
        verify(api).setMyCommands(context, List.of());
        edits.apply(801, id, new Edit(ENABLE, "help"));
        verify(api, times(2)).setMyCommands(context, commands);
    }

    @Test
    void changesAndResetsOnlySearchConfigurationThroughModifyBot() throws Exception {
        long id = managed(6201);
        var runtime = registry.active(id);
        String code = "group_search";
        assertThat(edits.view(801, id).groupSearch()).isNull();
        assertThatThrownBy(() -> edits.apply(801, id, new Edit(SEARCH_DEFAULT, "CHANNELS")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(features.enabled(801, id)).doesNotContainKey(code);
        edits.apply(801, id, new Edit(ENABLE, code));
        edits.apply(801, id, new Edit(HIDE_KEYBOARD, code));
        clearInvocations(api);
        assertThat(edits.view(801, id).groupSearch()).isEqualTo(GroupSearchSettings.DEFAULT);
        String path = PATH + "/" + id;
        var response =
                mvc.perform(
                                post(path)
                                        .secure(true)
                                        .header("Authorization", "Bearer " + KEY)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"field\":\"SEARCH_DEFAULT\",\"value\":\"CHANNELS\"}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(mapper.readTree(response).path("groupSearch").path("defaultScope").asText())
                .isEqualTo("CHANNELS");
        assertThat(response).doesNotContain(KEY, runtime.orElseThrow().token());
        edits.apply(801, id, new Edit(SEARCH_DEFAULT, "10"));
        edits.apply(801, id, new Edit(SEARCH_DEFAULT, "SHOW"));
        var changed = new GroupSearchSettings(Scope.CHANNELS, 10, false);
        assertThat(features.configuration(801, id, code)).isEqualTo(changed);
        for (String invalid :
                List.of("0", "6", "ALL_USERS", "password=secret", "{\"apiKey\":\"secret\"}"))
            assertThatThrownBy(() -> edits.apply(801, id, new Edit(SEARCH_DEFAULT, invalid)))
                    .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> features.updateConfiguration(801, id, "help", "10"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> features.configuration(802, id, code))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> features.resetConfiguration(802, id, code))
                .isInstanceOf(SecurityException.class);
        assertThat(edits.view(801, id).groupSearch()).isEqualTo(changed);
        edits.apply(801, id, new Edit(SEARCH_DEFAULT, "RESET"));
        assertThat(edits.view(801, id).groupSearch()).isEqualTo(GroupSearchSettings.DEFAULT);
        assertThat(features.enabled(801, id).get(code).showKeyboard()).isFalse();
        assertThat(
                        jdbc.queryForObject(
                                "select configuration::text from bot_features a join features f on f.id=a.feature_id where a.bot_id=? and f.feature_code='group_search'",
                                String.class,
                                id))
                .isEqualTo("{}");
        assertThat(registry.active(id)).isEqualTo(runtime);
        verifyNoInteractions(api);
    }

    @Test
    void copiesOnlySupportedSettingsWithBothOwnersChecked() {
        long source = managed(6202), target = managed(6203);
        owners.save(new BotOwner(6204, Status.ACTIVE));
        long foreign =
                service.register(
                                6204,
                                new BotRegistrationService.Request(
                                        token(6205), UpdateMode.WEBHOOK, null, null))
                        .botId();
        String code = "group_search";
        features.enable(801, source, code);
        features.enable(801, target, code);
        features.enable(6204, foreign, code);
        features.updateConfiguration(801, target, code, false);
        features.updateConfiguration(801, source, code, "3");
        features.disable(801, source, "chats");
        assertThatThrownBy(() -> features.copyConfiguration(801, foreign, target, code))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> features.copyConfiguration(801, source, foreign, code))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(
                        () ->
                                edits.apply(
                                        801,
                                        target,
                                        new Edit(
                                                COPY_SEARCH_SETTINGS,
                                                null,
                                                source,
                                                null,
                                                false,
                                                null)))
                .isInstanceOf(IllegalArgumentException.class);
        edits.apply(801, target, new Edit(COPY_SEARCH_SETTINGS, null, source, null, true, null));
        features.resetConfiguration(801, source, code);
        assertThat(edits.view(801, target).groupSearch().pageSize()).isEqualTo(3);
        assertThat(features.enabled(801, target)).containsKey("chats");
        assertThat(features.enabled(801, target).get(code).showKeyboard()).isFalse();
        assertThat(edits.view(801, source).groupSearch()).isEqualTo(GroupSearchSettings.DEFAULT);
        features.disable(801, target, code);
        assertThatThrownBy(() -> features.copyConfiguration(801, source, target, code))
                .isInstanceOf(IllegalArgumentException.class);
        features.enable(801, target, code);
        assertThat(features.searchDefaults(801, target).pageSize()).isEqualTo(3);
    }

    @Test
    void replacesOnlyConfirmedFeatureSettingsFromOwnedSource() {
        long source = managed(6104);
        long target = managed(6105);
        var before = registry.active(target);
        edits.apply(801, source, new Edit(DISABLE, "help"));
        edits.apply(801, source, new Edit(HIDE_KEYBOARD, "welcome"));
        edits.apply(801, source, new Edit(WELCOME, "Private"));
        assertThatThrownBy(
                        () ->
                                edits.apply(
                                        801,
                                        target,
                                        new Edit(COPY_ALL, null, source, null, false, null)))
                .isInstanceOf(IllegalArgumentException.class);
        owners.save(new BotOwner(6199, Status.ACTIVE));
        long foreign =
                service.register(
                                6199,
                                new BotRegistrationService.Request(
                                        token(6198), UpdateMode.WEBHOOK, null, null))
                        .botId();
        assertThatThrownBy(
                        () ->
                                edits.apply(
                                        801,
                                        target,
                                        new Edit(COPY_ALL, null, foreign, null, true, null)))
                .isInstanceOf(SecurityException.class);
        edits.apply(
                801, target, new Edit(COPY_SELECTED, null, source, Set.of("welcome"), true, null));
        assertThat(features.enabled(801, target).get("welcome").showKeyboard()).isFalse();
        assertThat(features.enabled(801, target)).containsKey("help");
        edits.apply(801, target, new Edit(COPY_ALL, null, source, null, true, null));
        assertThat(features.enabled(801, target)).containsOnlyKeys("welcome", "chats");
        assertThat(edits.view(801, target).welcome()).isNull();
        assertThat(registry.active(target)).isEqualTo(before);
        edits.apply(801, target, new Edit(DEFAULTS, null, null, null, true, null));
        assertThat(features.enabled(801, target)).containsOnlyKeys("welcome", "help", "chats");
        assertThat(features.enabled(801, target).get("welcome").showKeyboard()).isTrue();
    }

    @Test
    void confirmsWebhookRemovalAndReconnectsWithoutRestart() {
        long id = managed(6106);
        var original = registry.active(id).orElseThrow();
        var info =
                new java.util.concurrent.atomic.AtomicReference<>(
                        new WebhookInfo("https://example.org/api/telegram/webhook/" + id));
        when(api.getWebhookInfo(any())).thenAnswer(call -> info.get());
        var failure =
                catchThrowableOfType(
                        WebhookConfirmationRequired.class,
                        () -> edits.apply(801, id, new Edit(MODE, "LONG_POLLING")));
        assertThat(registry.active(id)).contains(original);
        assertThat(bots.findById(id).orElseThrow().getUpdateMode()).isEqualTo(UpdateMode.WEBHOOK);
        edits.apply(
                801, id, new Edit(MODE, "LONG_POLLING", null, null, false, failure.fingerprint()));
        var polling = registry.active(id).orElseThrow();
        verify(api).deleteWebhook(polling);
        assertThat(polling.mode()).isEqualTo(UpdateMode.LONG_POLLING);
        info.set(new WebhookInfo(""));
        edits.apply(801, id, new Edit(MODE, "WEBHOOK"));
        var current = registry.active(id).orElseThrow();
        assertThat(current.mode()).isEqualTo(UpdateMode.WEBHOOK);
        assertThat(current.webhookSecret()).isNotBlank().isNotEqualTo(original.webhookSecret());
        verify(api).setWebhook(current, "https://example.org/api/telegram/webhook/" + id);
    }

    @Test
    void failedReconnectCanBeRetriedWithSavedCredentials() {
        long id = managed(6107);
        String replacement = token(6107);
        doThrow(new TelegramApiException("unavailable", 503, null))
                .doNothing()
                .when(api)
                .setWebhook(any(), anyString());
        assertThatThrownBy(
                        () ->
                                edits.apply(
                                        801,
                                        id,
                                        new Edit(TOKEN, replacement, null, null, true, null)))
                .isInstanceOf(BotEditService.SyncFailed.class);
        assertThat(registry.active(id)).isEmpty();
        assertThat(bots.findById(id).orElseThrow().getToken()).isEqualTo(replacement);
        edits.apply(801, id, new Edit(MODE, "WEBHOOK"));
        assertThat(registry.active(id).orElseThrow().token()).isEqualTo(replacement);
    }

    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;

    @Test
    void publishesOnlyCommittedFeatureChangesAndReportsTelegramFailures() {
        long id = managed(6108);
        var context = registry.active(id).orElseThrow();
        clearInvocations(api);
        transactions.executeWithoutResult(
                tx -> {
                    features.disable(801, id, "help");
                    tx.setRollbackOnly();
                });
        verify(api, never()).setMyCommands(any(), any());
        assertThat(features.enabled(801, id)).containsKey("help");
        doThrow(new TelegramApiException("failure", 503, null))
                .when(api)
                .setMyCommands(eq(context), any());
        assertThatThrownBy(() -> edits.apply(801, id, new Edit(DISABLE, "help")))
                .isInstanceOf(BotEditService.SyncFailed.class);
        assertThat(features.enabled(801, id)).doesNotContainKey("help");
    }

    @Autowired BotManagementService management;

    @Test
    void rejectsLifecycleEditsAndFeatureChangesForMasterAndForeignOwners() {
        long id = managed(7101);
        var master =
                bots.save(
                        new Bot(
                                owners.findByTelegramUserId(801).orElseThrow(),
                                7102,
                                "main",
                                "Main",
                                token(7102),
                                BotType.MASTER,
                                Status.ACTIVE,
                                UpdateMode.LONG_POLLING,
                                null));
        for (var action : BotManagementService.Operation.values()) {
            assertThatThrownBy(() -> management.change(999, id, action))
                    .isInstanceOf(SecurityException.class);
            assertThatThrownBy(() -> management.change(801, master.getId(), action))
                    .isInstanceOf(SecurityException.class);
        }
        assertThatThrownBy(() -> management.remove(801, master.getId(), true))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> management.remove(999, id, true))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> features.disable(801, master.getId(), "welcome"))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> edits.apply(801, master.getId(), new Edit(NAME, "Forbidden")))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> edits.apply(801, id, new Edit(TOKEN, token(7101))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(registry.active(id)).isPresent();
    }

    @Test
    void distinguishesStoppedAndDisabledAndKeepsRepeatedActionsIdempotent() {
        long id = managed(7103);
        var first = registry.active(id).orElseThrow();
        clearInvocations(api);
        management.change(801, id, BotManagementService.Operation.START);
        verifyNoInteractions(api);
        management.change(801, id, BotManagementService.Operation.STOP);
        management.change(801, id, BotManagementService.Operation.STOP);
        assertThat(bots.findById(id).orElseThrow().getStatus()).isEqualTo(Status.STOPPED);
        assertThat(registry.active(id)).isEmpty();
        assertThatThrownBy(() -> management.remove(801, id, false))
                .isInstanceOf(IllegalArgumentException.class);
        management.change(801, id, BotManagementService.Operation.START);
        management.change(801, id, BotManagementService.Operation.RESTART);
        assertThat(registry.active(id)).contains(first);
        verify(api, times(2)).setWebhook(eq(first), anyString());
        management.change(801, id, BotManagementService.Operation.DISABLE);
        management.change(801, id, BotManagementService.Operation.STOP);
        assertThat(bots.findById(id).orElseThrow().getStatus()).isEqualTo(Status.DISABLED);
        assertThat(registry.active(id)).isEmpty();
        assertThatThrownBy(() -> management.change(801, id, BotManagementService.Operation.RESTART))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> management.change(801, id, BotManagementService.Operation.START))
                .isInstanceOf(IllegalStateException.class);
        management.change(801, id, BotManagementService.Operation.ENABLE);
        management.change(801, id, BotManagementService.Operation.ENABLE);
        assertThat(registry.active(id)).contains(first);
        verify(api, times(3)).setWebhook(eq(first), anyString());
    }

    @Test
    void disablingFailsClosedWhenTelegramCannotRemoveWebhook() {
        long id = managed(7104);
        var context = registry.active(id).orElseThrow();
        when(api.getWebhookInfo(context))
                .thenReturn(new WebhookInfo("https://example.org/api/telegram/webhook/" + id));
        doThrow(new TelegramApiException("unavailable", 503, null))
                .doNothing()
                .when(api)
                .deleteWebhook(context);
        assertThatThrownBy(() -> management.change(801, id, BotManagementService.Operation.DISABLE))
                .isInstanceOf(TelegramApiException.class);
        assertThat(registry.active(id)).isEmpty();
        assertThat(bots.findById(id).orElseThrow().getStatus()).isEqualTo(Status.DISABLED);
        management.change(801, id, BotManagementService.Operation.DISABLE);
        verify(api, times(2)).deleteWebhook(context);
    }

    @Test
    void registrationRetryKeepsTheOriginalFeatureSnapshot() {
        var source = managed(7201);
        features.disable(801, source, "help");
        features.updateConfiguration(801, source, "welcome", false);
        var request =
                new BotRegistrationService.Request(token(7202), UpdateMode.WEBHOOK, source, null);
        doThrow(new TelegramApiException("unavailable", 503, null))
                .doNothing()
                .when(api)
                .setWebhook(any(), anyString());
        assertThatThrownBy(() -> service.register(801, request))
                .isInstanceOf(TelegramApiException.class);
        long failedId = bots.findByTelegramBotId(7202).orElseThrow().getId();
        features.enable(801, source, "help");
        features.updateConfiguration(801, source, "welcome", true);
        var retry = service.register(801, request);
        assertThat(retry.botId()).isEqualTo(failedId);
        var copied = features.enabled(801, failedId);
        assertThat(copied).doesNotContainKey("help");
        assertThat(copied.get("welcome").showKeyboard()).isFalse();
    }
}

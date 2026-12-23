package com.smartai.telegrambot.service;

import static com.smartai.telegrambot.constants.TelegramConstants.BOT_TOKEN;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.smartai.telegrambot.dto.TelegramDtos.BotCommand;
import com.smartai.telegrambot.feature.FeatureRegistry;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchHandler;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchSettings;
import com.smartai.telegrambot.persistence.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("database")
public class BotEditService {
    public enum Field {
        NAME,
        DESCRIPTION,
        SHORT_DESCRIPTION,
        WELCOME,
        LANGUAGE,
        KEYBOARD,
        TYPING,
        COMMANDS,
        MODE,
        TOKEN,
        ENABLE,
        DISABLE,
        SHOW_KEYBOARD,
        HIDE_KEYBOARD,
        SEARCH_DEFAULT,
        COPY_SEARCH_SETTINGS,
        COPY_ALL,
        COPY_SELECTED,
        DEFAULTS
    }

    public record Edit(
            Field field,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String value,
            Long source,
            Set<String> selected,
            boolean confirmed,
            String confirmWebhookTakeover) {
        public Edit(Field field, String value) {
            this(field, value, null, null, false, null);
        }

        @Override
        public String toString() {
            return "Bot edit " + field;
        }
    }

    public record Feature(String code, String name, boolean enabled, boolean showKeyboard) {}

    public record Source(long id, String username) {}

    public record View(
            long id,
            String username,
            Status status,
            String displayName,
            String description,
            String shortDescription,
            String welcome,
            String language,
            boolean oneTime,
            boolean showTyping,
            List<BotCommand> commands,
            List<BotCommand> availableCommands,
            boolean automatic,
            UpdateMode mode,
            List<Feature> features,
            List<Source> sources,
            GroupSearchSettings groupSearch) {}

    public static class SyncFailed extends RuntimeException {
        SyncFailed(RuntimeException cause) {
            super("Saved locally but synchronization failed", cause);
        }
    }

    private final BotManagementService management;
    private final BotRepository bots;
    private final BotSettingsRepository settings;
    private final BotFeatureService features;
    private final FeatureRegistry catalog;
    private final TelegramApiService api;
    private final ObjectProvider<BotRegistry> runtime;

    public BotEditService(
            BotManagementService management,
            BotRepository bots,
            BotSettingsRepository settings,
            BotFeatureService features,
            FeatureRegistry catalog,
            TelegramApiService api,
            ObjectProvider<BotRegistry> runtime) {
        this.management = management;
        this.bots = bots;
        this.settings = settings;
        this.features = features;
        this.catalog = catalog;
        this.api = api;
        this.runtime = runtime;
    }

    private BotSettings preferences(long id) {
        return settings.findById(id).orElseGet(() -> new BotSettings(id, null, null, null, null));
    }

    @Transactional(readOnly = true)
    public View view(long actor, long id) {
        var bot = management.owned(actor, id);
        var prefs = preferences(id);
        var enabled = catalog.enabled(id, bot.getStatus());
        var options =
                features.available().stream()
                        .map(
                                f -> {
                                    var config = enabled.get(f.getFeatureCode());
                                    return new Feature(
                                            f.getFeatureCode(),
                                            f.getDisplayName(),
                                            config != null,
                                            config == null || config.showKeyboard());
                                })
                        .toList();
        var allowed = catalog.availableCommands(enabled);
        var sources =
                bots.managed(actor, true, Pageable.unpaged()).stream()
                        .filter(b -> b.getId() != id)
                        .map(b -> new Source(b.getId(), b.getUsername()))
                        .toList();
        return new View(
                id,
                bot.getUsername(),
                bot.getStatus(),
                bot.getDisplayName(),
                bot.getDescription(),
                bot.getShortDescription(),
                prefs.getWelcomeMessage(),
                prefs.getLanguage(),
                prefs.oneTimeKeyboard(),
                prefs.isShowTyping(),
                catalog.commands(bot, allowed),
                allowed,
                bot.getCommands() == null,
                bot.getUpdateMode(),
                options,
                sources,
                bot.getStatus() == Status.ACTIVE && enabled.containsKey(GroupSearchHandler.CODE)
                        ? features.searchDefaults(actor, id)
                        : null);
    }

    @Transactional(propagation = Propagation.NEVER)
    public void apply(long actor, long id, Edit edit) {
        var registry = runtime.getObject();
        synchronized (registry) {
            var bot = management.owned(actor, id);
            if (bot.getStatus() != Status.ACTIVE
                    && bot.getStatus() != Status.DISABLED
                    && bot.getStatus() != Status.STOPPED) throw new IllegalArgumentException();
            if (edit.field() == null) throw new IllegalArgumentException();
            if (edit.value() == null
                    && !Set.of(
                                    Field.COPY_ALL,
                                    Field.COPY_SELECTED,
                                    Field.COPY_SEARCH_SETTINGS,
                                    Field.DEFAULTS)
                            .contains(edit.field())) throw new IllegalArgumentException();
            String value = Objects.requireNonNullElse(edit.value(), "").strip();
            if (edit.field() != Field.TOKEN && BOT_TOKEN.matcher(value).find())
                throw new IllegalArgumentException();
            switch (edit.field()) {
                case WELCOME, LANGUAGE, KEYBOARD, TYPING -> {
                    updatePreferences(id, edit.field(), value);
                    return;
                }
                case NAME -> {
                    if (value.isEmpty() || value.lines().count() != 1)
                        throw new IllegalArgumentException();
                    bot.setDisplayName(limited(value, 64));
                }
                case DESCRIPTION -> bot.setDescription(limited(value, 512));
                case SHORT_DESCRIPTION -> bot.setShortDescription(limited(value, 120));
                case COMMANDS -> bot.setCommands(parseCommands(bot, value));
                case MODE, TOKEN -> {
                    reconnect(registry, bot, edit, value);
                    return;
                }
                case ENABLE -> {
                    features.enable(actor, id, value);
                    return;
                }
                case DISABLE -> {
                    features.disable(actor, id, value);
                    return;
                }
                case SEARCH_DEFAULT -> {
                    if (value.equals("RESET"))
                        features.resetConfiguration(actor, id, GroupSearchHandler.CODE);
                    else features.updateSearchDefault(actor, id, value);
                    return;
                }
                case COPY_SEARCH_SETTINGS -> {
                    if (!edit.confirmed() || edit.source() == null)
                        throw new IllegalArgumentException();
                    features.copyConfiguration(actor, edit.source(), id, GroupSearchHandler.CODE);
                    return;
                }
                case SHOW_KEYBOARD, HIDE_KEYBOARD -> {
                    features.updateConfiguration(
                            actor, id, value, edit.field() == Field.SHOW_KEYBOARD);
                    return;
                }
                case COPY_ALL, COPY_SELECTED, DEFAULTS -> {
                    if (edit.field() != Field.DEFAULTS && edit.source() == null
                            || edit.field() == Field.COPY_SELECTED && edit.selected() == null)
                        throw new IllegalArgumentException();
                    features.replace(
                            actor,
                            id,
                            edit.field() == Field.DEFAULTS ? null : edit.source(),
                            edit.field() == Field.COPY_SELECTED ? edit.selected() : null,
                            edit.confirmed());
                    return;
                }
            }
            var context = BotContext.from(bot, bot.getStatus() == Status.ACTIVE, false);
            bots.save(bot);
            synchronize(
                    () -> {
                        switch (edit.field()) {
                            case NAME -> api.setMyName(context, value);
                            case DESCRIPTION -> api.setMyDescription(context, value);
                            case SHORT_DESCRIPTION -> api.setMyShortDescription(context, value);
                            default ->
                                    api.setMyCommands(
                                            context, catalog.commands(id, bot.getStatus()));
                        }
                    });
        }
    }

    private void updatePreferences(long id, Field field, String value) {
        var prefs = preferences(id);
        switch (field) {
            case WELCOME -> prefs.setWelcomeMessage(value.isEmpty() ? null : limited(value, 3000));
            case LANGUAGE -> {
                if (!Arrays.asList(Locale.getISOLanguages()).contains(value))
                    throw new IllegalArgumentException();
                prefs.setLanguage(value);
            }
            case TYPING -> {
                if (!Set.of("ON", "OFF").contains(value)) throw new IllegalArgumentException();
                prefs.setShowTyping(value.equals("ON"));
            }
            case KEYBOARD -> {
                if (!Set.of("once", "persistent").contains(value))
                    throw new IllegalArgumentException();
                var json = JsonNodeFactory.instance.objectNode();
                if (prefs.getKeyboardPreferences()
                        instanceof com.fasterxml.jackson.databind.node.ObjectNode existing)
                    json.setAll(existing);
                prefs.setKeyboardPreferences(json.put("oneTime", value.equals("once")));
            }
            default -> throw new IllegalArgumentException();
        }
        settings.save(prefs);
    }

    private void reconnect(BotRegistry registry, Bot bot, Edit edit, String value) {
        if (edit.field() == Field.TOKEN) {
            if (!edit.confirmed() || !BotRegistrationService.validToken(value))
                throw new IllegalArgumentException();
            if (bot.getUpdateMode() == UpdateMode.WEBHOOK && !value.equals(bot.getToken()))
                bot.changeMode(UpdateMode.WEBHOOK, BotRegistrationService.newSecret());
            bot.rotateToken(value);
        } else {
            var mode = UpdateMode.valueOf(value);
            if (mode != bot.getUpdateMode()
                    || mode == UpdateMode.WEBHOOK && bot.getWebhookSecret() == null)
                bot.changeMode(
                        mode,
                        mode == UpdateMode.WEBHOOK ? BotRegistrationService.newSecret() : null);
        }
        var identity = api.getMe(bot.getToken());
        if (identity == null || !Objects.equals(identity.id(), bot.getTelegramBotId()))
            throw new IllegalArgumentException();
        var next = BotContext.from(bot, bot.getStatus() == Status.ACTIVE, false);
        registry.validateTransport(next, edit.confirmWebhookTakeover());
        bots.save(bot);
        synchronize(() -> registry.reconfigure(next, edit.confirmWebhookTakeover()));
    }

    private static void synchronize(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException failure) {
            throw new SyncFailed(failure);
        }
    }

    private static String limited(String text, int limit) {
        if (text.codePointCount(0, text.length()) > limit) throw new IllegalArgumentException();
        return text;
    }

    private List<BotCommand> parseCommands(Bot bot, String text) {
        if (text.isEmpty()) return null;
        var allowed = new HashSet<String>();
        for (var command : catalog.availableCommands(bot.getId(), bot.getStatus()))
            allowed.add(command.command());
        List<BotCommand> result = new ArrayList<>();
        for (String line : text.lines().toList()) {
            var parts = line.strip().split("\\s+", 2);
            if (parts.length != 2 || !allowed.remove(parts[0]) || result.size() >= 100)
                throw new IllegalArgumentException();
            result.add(new BotCommand(parts[0], limited(parts[1], 256)));
        }
        return result;
    }
}

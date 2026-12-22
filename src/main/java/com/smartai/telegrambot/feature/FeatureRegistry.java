package com.smartai.telegrambot.feature;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.persistence.Bot;
import com.smartai.telegrambot.persistence.BotFeatureRepository;
import com.smartai.telegrambot.persistence.BotRepository;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.persistence.Status;
import com.smartai.telegrambot.service.BotContext;
import com.smartai.telegrambot.service.TypingIndicator;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.stereotype.Component;

@Component
public class FeatureRegistry {
    private static final Logger log = LoggerFactory.getLogger(FeatureRegistry.class);
    private final Map<String, BotFeature> features = new LinkedHashMap<>();
    private final Map<String, String> actions = new HashMap<>();
    private final Optional<BotFeatureRepository> assignments;
    private final List<String> defaults;

    private final Optional<BotRepository> bots;
    private final Optional<TypingIndicator> typing;

    public FeatureRegistry(
            List<BotFeature> implementations, Optional<BotFeatureRepository> assignments) {
        this(implementations, assignments, Optional.empty(), Optional.empty());
    }

    @Autowired
    public FeatureRegistry(
            List<BotFeature> implementations,
            Optional<BotFeatureRepository> assignments,
            Optional<BotRepository> bots,
            Optional<TypingIndicator> typing) {
        this.typing = typing;
        this.bots = bots;
        this.assignments = assignments;
        var ordered = new ArrayList<>(implementations);
        Comparator<BotFeature> order = AnnotationAwareOrderComparator.INSTANCE::compare;
        ordered.sort(order.thenComparing(f -> f.metadata().code()));
        for (var feature : ordered) {
            var metadata = feature.metadata();
            String code = metadata.code();
            if (!code.matches("[a-z][a-z0-9_]{0,63}")
                    || features.putIfAbsent(code, feature) != null)
                throw new IllegalStateException("Invalid or duplicate feature code: " + code);
            for (var command : metadata.commands()) addAction("/" + command.command(), code);
            for (var action : metadata.menuActions()) addAction(action.strip(), code);
        }
        defaults =
                metadata().stream()
                        .filter(BotFeature.Metadata::enabledByDefault)
                        .map(BotFeature.Metadata::code)
                        .toList();
        if (metadata().stream().filter(BotFeature.Metadata::fallbackForInput).count() > 1)
            throw new IllegalStateException("Only one feature may handle unmatched input");
    }

    private void addAction(String text, String code) {
        if (actions.putIfAbsent(text, code) != null)
            throw new IllegalStateException("Duplicate feature action: " + text);
    }

    public Optional<BotFeature> find(String code) {
        return Optional.ofNullable(features.get(code));
    }

    public boolean available(String code, long botId) {
        var feature = features.get(code);
        if (feature == null) return false;
        for (var capability : feature.metadata().requiredCapabilities()) {
            try {
                if (!capability.ready().test(botId)) return false;
            } catch (RuntimeException | LinkageError e) {
                log.warn(
                        "Readiness check failed for feature {} capability {} ({})",
                        code,
                        capability.name(),
                        e.getClass().getSimpleName());
                return false;
            }
        }
        return true;
    }

    public Optional<String> callbackCode(String data) {
        if (data == null || data.getBytes(StandardCharsets.UTF_8).length > 64)
            return Optional.empty();
        var feature = features.get(data);
        if (feature != null) return Optional.of(data);
        var parts = data.split(":", 3);
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank())
            return Optional.empty();
        feature = features.get(parts[0]);
        return feature != null && feature.metadata().callbackActions().contains(parts[1])
                ? Optional.of(parts[0])
                : Optional.empty();
    }

    public Optional<String> fallback(long botId) {
        var enabled = enabled(botId);
        return features.entrySet().stream()
                .filter(entry -> enabled.containsKey(entry.getKey()))
                .filter(entry -> entry.getValue().metadata().fallbackForInput())
                .map(Map.Entry::getKey)
                .findFirst();
    }

    public List<BotFeature.Metadata> metadata() {
        return features.values().stream().map(BotFeature::metadata).toList();
    }

    public String action(String text) {
        if (text == null) return null;
        if (!text.startsWith("/")) return actions.get(text);
        var command = text.toLowerCase(Locale.ROOT);
        return actions.get(command.startsWith("/language ") ? "/language" : command);
    }

    public record Enabled(BotFeature.Metadata metadata, boolean showKeyboard) {}

    public Map<String, Enabled> enabled(long botId) {
        return enabled(botId, Status.ACTIVE);
    }

    public Map<String, Enabled> enabled(long botId, Status status) {
        Map<String, Enabled> result = new LinkedHashMap<>();
        if (assignments.isEmpty() || botId < 0) {
            for (String code : defaults)
                result.put(code, new Enabled(features.get(code).metadata(), true));
        } else {
            for (var row : assignments.get().enabled(botId, status)) {
                var feature = features.get(row.getCode());
                if (feature != null)
                    result.put(
                            row.getCode(), new Enabled(feature.metadata(), row.getShowKeyboard()));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    public List<String> menuActions(Map<String, Enabled> enabled) {
        return features.entrySet().stream()
                .filter(
                        entry ->
                                enabled.containsKey(entry.getKey())
                                        && enabled.get(entry.getKey()).showKeyboard())
                .flatMap(entry -> entry.getValue().metadata().menuActions().stream().sorted())
                .toList();
    }

    public void assignDefaults(long botId) {
        if (botId > 0 && !defaults.isEmpty())
            assignments.ifPresent(repo -> repo.initializeDefaults(botId, defaults));
    }

    public List<BotCommand> initialize(BotContext bot) {
        if (bot.type() == BotType.MASTER && assignments.isPresent()) {
            return List.of(
                    new BotCommand("start", "Open management"),
                    new BotCommand("menu", "Main menu"),
                    new BotCommand("addbot", "Add new bot"),
                    new BotCommand("mybots", "My bots"),
                    new BotCommand("cancel", "Cancel current action"),
                    new BotCommand("help", "Management help"));
        }
        long botId = bot.id();
        assignDefaults(botId);
        return commands(botId, Status.ACTIVE);
    }

    public List<BotCommand> commands(long botId, Status status) {
        var allowed = availableCommands(botId, status);
        if (botId < 0 || bots.isEmpty()) return allowed;
        return commands(bots.get().findById(botId).orElseThrow(), allowed);
    }

    public List<BotCommand> commands(Bot bot, List<BotCommand> allowed) {
        var custom = bot.getCommands();
        if (custom == null) return allowed;
        var names = allowed.stream().map(BotCommand::command).toList();
        return custom.stream().filter(c -> names.contains(c.command())).toList();
    }

    public List<BotCommand> availableCommands(long botId, Status status) {
        return availableCommands(enabled(botId, status));
    }

    public List<BotCommand> availableCommands(Map<String, Enabled> enabled) {
        return metadata().stream()
                .filter(m -> enabled.containsKey(m.code()))
                .flatMap(m -> m.commands().stream())
                .toList();
    }

    public boolean execute(
            String code,
            BotContext bot,
            Message message,
            CallbackQuery callback,
            boolean continuation) {
        if (!bot.enabled() || code == null) return false;
        var enabled = enabled(bot.id());
        var settings = enabled.get(code);
        if (settings == null || !available(code, bot.id())) return false;
        if (bot.type() == BotType.MANAGED)
            typing.ifPresent(indicator -> indicator.show(bot, message.chat().id()));
        features.get(code)
                .execute(
                        new BotFeature.Request(
                                bot,
                                message,
                                callback,
                                continuation,
                                settings.showKeyboard(),
                                menuActions(enabled)));
        return true;
    }

    public void cancel(BotContext bot, Message message) {
        if (!bot.enabled()) return;
        var enabled = enabled(bot.id());
        for (var entry : enabled.entrySet()) {
            if (!available(entry.getKey(), bot.id())) continue;
            features.get(entry.getKey())
                    .cancel(
                            new BotFeature.Request(
                                    bot,
                                    message,
                                    null,
                                    false,
                                    entry.getValue().showKeyboard(),
                                    menuActions(enabled)));
        }
    }
}

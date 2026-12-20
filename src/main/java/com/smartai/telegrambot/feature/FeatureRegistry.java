package com.smartai.telegrambot.feature;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.persistence.Bot;
import com.smartai.telegrambot.persistence.BotFeatureRepository;
import com.smartai.telegrambot.persistence.BotRepository;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.persistence.BotUserId;
import com.smartai.telegrambot.persistence.Status;
import com.smartai.telegrambot.service.BotContext;
import com.smartai.telegrambot.service.ConversationService;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.stereotype.Component;

@Component
public class FeatureRegistry {
    private final Map<String, BotFeature> features = new LinkedHashMap<>();
    private final Map<String, String> actions = new HashMap<>();
    private final Optional<BotFeatureRepository> assignments;
    private final List<String> defaults;

    private final Optional<BotRepository> bots;
    private final Optional<ConversationService> chats;

    public FeatureRegistry(
            List<BotFeature> implementations, Optional<BotFeatureRepository> assignments) {
        this(implementations, assignments, Optional.empty(), Optional.empty());
    }

    @Autowired
    public FeatureRegistry(
            List<BotFeature> implementations,
            Optional<BotFeatureRepository> assignments,
            Optional<BotRepository> bots,
            Optional<ConversationService> chats) {
        this.chats = chats;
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
    }

    private void addAction(String text, String code) {
        if (actions.putIfAbsent(text, code) != null)
            throw new IllegalStateException("Duplicate feature action: " + text);
    }

    public Optional<BotFeature> find(String code) {
        return Optional.ofNullable(features.get(code));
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
                .filter(entry -> enabled.containsKey(entry.getKey()))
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
        if (settings == null) return false;
        if (bot.type() == BotType.MANAGED && !code.equals("chats") && chats.isPresent()) {
            var actor = callback == null ? message.from() : callback.from();
            if (actor == null || actor.id() == null || !actor.id().equals(message.chat().id()))
                return false;
            chats.get().selectFeature(new BotUserId(bot.id(), actor.id()), code);
        }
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
}

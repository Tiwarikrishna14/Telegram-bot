package com.smartai.telegrambot.feature;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.service.BotContext;
import java.util.List;
import java.util.Set;
import java.util.function.LongPredicate;

public interface BotFeature {
    enum Category {
        AI("AI"),
        TELEGRAM("Telegram"),
        DOCUMENT("Document"),
        IMAGE("Image"),
        CAREER("Career"),
        UTILITY("Utility"),
        SYSTEM("System");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    record Capability(String name, LongPredicate ready) {}

    record Metadata(
            String code,
            String displayName,
            String description,
            List<BotCommand> commands,
            Set<String> menuActions,
            boolean enabledByDefault,
            Set<String> callbackActions,
            boolean fallbackForInput,
            Category category,
            List<Capability> requiredCapabilities) {
        public Metadata {
            commands = List.copyOf(commands);
            menuActions = Set.copyOf(menuActions);
            callbackActions = Set.copyOf(callbackActions);
            requiredCapabilities = List.copyOf(requiredCapabilities);
        }

        public Metadata(
                String code,
                String displayName,
                String description,
                List<BotCommand> commands,
                Set<String> menuActions,
                boolean enabledByDefault,
                Set<String> callbackActions,
                boolean fallbackForInput) {
            this(
                    code,
                    displayName,
                    description,
                    commands,
                    menuActions,
                    enabledByDefault,
                    callbackActions,
                    fallbackForInput,
                    Category.SYSTEM,
                    List.of());
        }

        public Metadata(
                String code,
                String displayName,
                String description,
                List<BotCommand> commands,
                Set<String> menuActions,
                boolean enabledByDefault) {
            this(
                    code,
                    displayName,
                    description,
                    commands,
                    menuActions,
                    enabledByDefault,
                    Set.of(),
                    false);
        }
    }

    record Request(
            BotContext bot,
            Message message,
            CallbackQuery callback,
            boolean continuation,
            boolean showKeyboard,
            List<String> menuActions) {}

    Metadata metadata();

    default FeatureConfiguration defaultConfiguration() {
        return null;
    }

    void execute(Request request);

    default void cancel(Request request) {}

    default void onDisabled(long botId) {}
}

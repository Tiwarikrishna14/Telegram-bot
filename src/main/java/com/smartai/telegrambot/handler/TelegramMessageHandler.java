package com.smartai.telegrambot.handler;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.FeatureConversations;
import com.smartai.telegrambot.feature.FeatureRegistry;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.service.BotContext;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class TelegramMessageHandler {
    private final Optional<MasterBotHandler> management;
    private final FeatureRegistry features;
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;

    private final FeatureConversations conversations;

    public TelegramMessageHandler(
            FeatureRegistry features,
            TelegramApiService api,
            TelegramKeyboardService keyboard,
            FeatureConversations conversations,
            Optional<MasterBotHandler> management) {
        this.management = management;
        this.conversations = conversations;
        this.features = features;
        this.api = api;
        this.keyboard = keyboard;
    }

    public void callback(BotContext bot, CallbackQuery callback) {
        if (callback.id() == null) return;
        api.answerCallbackQuery(bot, callback.id());
        var message = callback.message();
        if (message == null
                || message.chat() == null
                || message.chat().id() == null
                || !"private".equalsIgnoreCase(message.chat().type())
                || callback.from() == null
                || !message.chat().id().equals(callback.from().id())) return;
        if (bot.type() == BotType.MASTER && management.isPresent()) {
            management.get().handle(bot, message, callback);
            return;
        }
        if (!bot.enabled()) return;
        var code = features.callbackCode(callback.data());
        if (code.isEmpty()) return;
        conversations.clear(bot.id(), message.chat().id(), callback.from().id());
        if (!features.execute(code.get(), bot, message, callback, false))
            respond(bot, message.chat().id(), "This feature is unavailable.");
    }

    public void handle(BotContext bot, Message message) {
        if (message.chat() == null || message.chat().id() == null) return;
        Long id = message.chat().id();
        if (!"private".equalsIgnoreCase(message.chat().type())) {
            api.sendMessage(
                    bot,
                    new SendMessageRequest(
                            id, "This bot currently supports private chats only.", null));
            return;
        }
        if (bot.type() == BotType.MASTER && management.isPresent()) {
            management.get().handle(bot, message, null);
            return;
        }
        if (!bot.enabled()) return;
        if (message.from() != null && !id.equals(message.from().id())) return;
        String text = message.text();
        if (text != null) text = text.strip();
        boolean hasText = text != null && !text.isBlank();
        String input =
                switch (text) {
                    case "Back" -> "/back";
                    case "Cancel" -> "/cancel";
                    case null, default -> text;
                };
        String action = hasText ? features.action(input) : null;
        boolean hasMedia = message.document() != null || message.photo() != null;
        Long userId = message.from() == null ? null : message.from().id();
        String pendingCode =
                userId == null || !hasText && !hasMedia
                        ? null
                        : conversations.takeReply(bot.id(), id, userId);
        if (hasText && (action != null || input.startsWith("/"))) {
            if ("/back".equalsIgnoreCase(input) || "/cancel".equalsIgnoreCase(input))
                features.cancel(bot, message);
            if (action != null && features.execute(action, bot, message, null, false)) return;
            respond(bot, id, action == null ? "Unknown command." : "This feature is unavailable.");
            return;
        }
        if (pendingCode != null && (hasText || hasMedia)) {
            if (features.execute(pendingCode, bot, message, null, true)) return;
            respond(bot, id, "This feature is unavailable.");
            return;
        }
        if (hasText && !text.startsWith("/") || hasMedia) {
            var fallback = features.fallback(bot.id());
            if (fallback.isPresent() && features.execute(fallback.get(), bot, message, null, false))
                return;
        }
        respond(
                bot,
                id,
                text == null || text.isBlank()
                        ? "Please send text or use the menu."
                        : text.startsWith("/")
                                ? "Unknown command."
                                : "That action is unavailable.");
    }

    private void respond(BotContext bot, long chatId, String reply) {
        var enabled = features.enabled(bot.id());
        var menu = enabled.get("welcome");
        var markup =
                menu != null && !menu.showKeyboard()
                        ? new RemoveKeyboard(true)
                        : keyboard.mainKeyboard(bot, features.menuActions(enabled), chatId);
        api.sendMessage(bot, new SendMessageRequest(chatId, reply, markup));
    }
}

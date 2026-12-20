package com.smartai.telegrambot.handler;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.FeatureConversations;
import com.smartai.telegrambot.feature.FeatureRegistry;
import com.smartai.telegrambot.persistence.BotType;
import com.smartai.telegrambot.persistence.BotUserId;
import com.smartai.telegrambot.service.BotContext;
import com.smartai.telegrambot.service.ConversationService;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class TelegramMessageHandler {
    private final Optional<MasterBotHandler> management;
    private final FeatureRegistry features;
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;

    private final FeatureConversations conversations;

    private final Optional<ConversationService> chats;

    public TelegramMessageHandler(
            FeatureRegistry features,
            TelegramApiService api,
            TelegramKeyboardService keyboard,
            FeatureConversations conversations,
            Optional<MasterBotHandler> management) {
        this(features, api, keyboard, conversations, management, Optional.empty());
    }

    @Autowired
    public TelegramMessageHandler(
            FeatureRegistry features,
            TelegramApiService api,
            TelegramKeyboardService keyboard,
            FeatureConversations conversations,
            Optional<MasterBotHandler> management,
            Optional<ConversationService> chats) {
        this.chats = chats;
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
        if (callback.data() == null || !bot.enabled()) return;
        String code = callback.data().startsWith("chats:") ? "chats" : callback.data();
        if (features.find(code).isEmpty()) return;
        var owner = new BotUserId(bot.id(), message.chat().id());
        chats.ifPresent(service -> service.register(owner));
        conversations.takeReply(bot.id(), message.chat().id(), callback.from().id());
        if (!features.execute(code, bot, message, callback, false))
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
        var owner = new BotUserId(bot.id(), id);
        if (chats.isPresent()) {
            if (message.from() == null || !id.equals(message.from().id())) return;
            chats.get().register(owner);
        }
        String text = message.text();
        if (text != null && !text.isBlank()) {
            text = text.strip();
            String action =
                    features.action(
                            switch (text) {
                                case "Back" -> "/back";
                                case "Cancel" -> "/cancel";
                                default -> text;
                            });
            String pendingCode =
                    message.from() == null || message.from().id() == null
                            ? null
                            : conversations.takeReply(bot.id(), id, message.from().id());
            boolean continuation = action == null && !text.startsWith("/") && pendingCode != null;
            if (continuation) action = pendingCode;
            if (action != null) {
                if (!features.execute(action, bot, message, null, continuation))
                    respond(bot, id, "This feature is unavailable.");
                return;
            }
        }
        if (chats.isPresent()
                && ((text != null && !text.isBlank() && !text.startsWith("/"))
                        || message.document() != null
                        || message.photo() != null)
                && features.execute("chats", bot, message, null, false)) return;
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

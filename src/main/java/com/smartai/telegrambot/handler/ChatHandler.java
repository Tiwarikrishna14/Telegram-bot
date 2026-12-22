package com.smartai.telegrambot.handler;

import static com.smartai.telegrambot.constants.TelegramConstants.BOT_TOKEN;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.BotFeature;
import com.smartai.telegrambot.persistence.BotUserId;
import com.smartai.telegrambot.service.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Profile("database")
@Order(3)
public class ChatHandler implements BotFeature {
    private static final Metadata CHATS =
            new Metadata(
                    "chats",
                    "Conversations",
                    "Save messages and manage private chats",
                    List.of(
                            new BotCommand("newchat", "New chat"),
                            new BotCommand("history", "Chat history"),
                            new BotCommand("clear", "Clear active chat"),
                            new BotCommand("delete", "Delete active conversation"),
                            new BotCommand(
                                    "language", "Set your keyboard language, e.g. /language es")),
                    Set.of("New Chat", "Chat History", "Clear Chat", "Delete Conversation"),
                    true,
                    Set.of("list", "select", "messages", "clear", "delete", "cancel"),
                    true,
                    Category.TELEGRAM,
                    List.of());
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;
    private final ConversationService chats;

    public ChatHandler(
            TelegramApiService api, TelegramKeyboardService keyboard, ConversationService chats) {
        this.api = api;
        this.keyboard = keyboard;
        this.chats = chats;
    }

    public Metadata metadata() {
        return CHATS;
    }

    public void execute(Request request) {
        long chatId = request.message().chat().id();
        if (request.callback() == null
                && (request.message().from() == null
                        || !Objects.equals(request.message().from().id(), chatId))) return;
        var owner = new BotUserId(request.bot().id(), chatId);
        chats.register(owner);
        SendMessageRequest response;
        try {
            response =
                    request.callback() == null ? message(owner, request) : callback(owner, request);
        } catch (SecurityException | IllegalArgumentException denied) {
            response =
                    reply(
                            request,
                            "This conversation or action is unavailable. Use /history or /newchat.");
        }
        api.sendMessage(request.bot(), response);
    }

    @Override
    public void cancel(Request request) {
        if (request.message().from() == null) return;
        chats.cancelPendingActionIfPresent(
                new BotUserId(request.bot().id(), request.message().from().id()));
    }

    private SendMessageRequest reply(Request request, String text) {
        return new SendMessageRequest(
                request.message().chat().id(), text, keyboard.replyKeyboard(request));
    }

    private SendMessageRequest message(BotUserId owner, Request request) {
        var message = request.message();
        String text = Objects.requireNonNullElse(message.text(), "").strip();
        String command = text.startsWith("/") ? text.toLowerCase(Locale.ROOT) : text;
        if (command.equals("/language") || command.startsWith("/language ")) {
            var language = command.substring(9).strip();
            if (!chats.language(owner, language))
                return reply(
                        request,
                        "Use /language followed by a two-letter language code, e.g. /language es.");
            return reply(request, "Keyboard language saved for this bot.");
        }
        return switch (command) {
            case "/newchat", "New Chat" ->
                    reply(
                            request,
                            "Started chat #"
                                    + chats.newChat(owner)
                                    + ". Send text, a photo or a document.");
            case "/history", "Chat History" -> list(owner, 0);
            case "/clear", "Clear Chat" -> confirm(owner, "clear");
            case "/delete", "Delete Conversation" -> confirm(owner, "delete");
            default -> {
                if (BOT_TOKEN.matcher(text).find()
                        || BOT_TOKEN
                                .matcher(Objects.requireNonNullElse(message.caption(), ""))
                                .find())
                    yield reply(
                            request,
                            "Apparent bot token detected. Message not saved. Revoke the token in BotFather.");
                yield reply(request, "Saved to chat #" + chats.append(owner, message) + ".");
            }
        };
    }

    private SendMessageRequest callback(BotUserId owner, Request request) {
        String[] parts = request.callback().data().split(":", -1);
        if (parts.length < 3 || parts.length != (parts[1].equals("messages") ? 4 : 3))
            throw new IllegalArgumentException();
        long id = Long.parseLong(parts[2]);
        return switch (parts[1]) {
            case "list" -> list(owner, Integer.parseInt(parts[2]));
            case "select" -> {
                chats.select(owner, id);
                yield history(owner, id, 0);
            }
            case "messages" -> {
                yield history(owner, id, Integer.parseInt(parts[3]));
            }
            case "clear", "delete" -> {
                chats.confirmRemoval(owner, id, parts[1]);
                yield reply(
                        request,
                        parts[1].equals("clear") ? "Chat cleared." : "Conversation deleted.");
            }
            case "cancel" -> {
                chats.cancelRemoval(owner, id);
                yield reply(request, "Cancelled.");
            }
            default -> throw new IllegalArgumentException();
        };
    }

    private SendMessageRequest confirm(BotUserId owner, String action) {
        long id = chats.requestRemoval(owner, action);
        String label = action.equals("clear") ? "Clear messages in" : "Delete";
        return new SendMessageRequest(
                owner.telegramUserId(),
                label + " chat #" + id + "? This cannot be undone.",
                new InlineKeyboard(
                        List.of(
                                List.of(
                                        new InlineButton(
                                                "Confirm", "chats:" + action + ":" + id, null),
                                        new InlineButton("Cancel", "chats:cancel:" + id, null)))));
    }

    private SendMessageRequest list(BotUserId owner, int page) {
        var slice = chats.list(owner, page);
        var rows = new ArrayList<List<InlineButton>>();
        for (var chat : slice)
            rows.add(
                    List.of(
                            new InlineButton(
                                    "Chat #" + chat.getId(),
                                    "chats:select:" + chat.getId(),
                                    null)));
        if (slice.hasNext())
            rows.add(List.of(new InlineButton("Older chats", "chats:list:" + (page + 1), null)));
        if (page > 0)
            rows.add(List.of(new InlineButton("Newer chats", "chats:list:" + (page - 1), null)));
        return new SendMessageRequest(
                owner.telegramUserId(),
                rows.isEmpty() ? "No chats yet. Use /newchat." : "Select a conversation.",
                rows.isEmpty() ? null : new InlineKeyboard(rows));
    }

    private SendMessageRequest history(BotUserId owner, long id, int page) {
        var slice = chats.history(owner, id, page);
        var text = new StringBuilder("Chat #").append(id);
        if (slice.isEmpty()) text.append("\nNo messages.");
        for (var entry : slice.getContent().reversed()) {
            text.append("\n\n");
            if (entry.getMedia() != null) text.append(entry.isPhoto() ? "[Photo] " : "[Document] ");
            var body = Objects.requireNonNullElse(entry.getBody(), "");
            text.append(body.length() > 700 ? body.substring(0, 700) + "…" : body);
        }
        var rows = new ArrayList<List<InlineButton>>();
        String prefix = "chats:messages:" + id + ":";
        if (slice.hasNext())
            rows.add(List.of(new InlineButton("Older messages", prefix + (page + 1), null)));
        if (page > 0)
            rows.add(List.of(new InlineButton("Newer messages", prefix + (page - 1), null)));
        rows.add(List.of(new InlineButton("Back", "chats:list:0", null)));
        return new SendMessageRequest(
                owner.telegramUserId(), text.toString(), new InlineKeyboard(rows));
    }
}

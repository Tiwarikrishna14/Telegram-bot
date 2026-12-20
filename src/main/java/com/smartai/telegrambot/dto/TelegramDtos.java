package com.smartai.telegrambot.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class TelegramDtos {
    private TelegramDtos() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ApiResponse<T>(
            boolean ok,
            T result,
            String description,
            @JsonProperty("error_code") Integer errorCode,
            Parameters parameters) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Parameters(@JsonProperty("retry_after") Integer retryAfter) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Update(
            @JsonProperty("update_id") Long updateId,
            Message message,
            @JsonProperty("callback_query") CallbackQuery callbackQuery) {
        public Update(Long updateId, Message message) {
            this(updateId, message, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CallbackQuery(String id, User from, Message message, String data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Message(
            @JsonProperty("message_id") Long messageId,
            Chat chat,
            User from,
            String text,
            String caption,
            List<PhotoSize> photo,
            Document document) {
        public Message(Long messageId, Chat chat, User from, String text) {
            this(messageId, chat, from, text, null, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PhotoSize(
            @JsonProperty("file_id") String fileId,
            @JsonProperty("file_unique_id") String fileUniqueId,
            int width,
            int height,
            @JsonProperty("file_size") Long fileSize) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Document(
            @JsonProperty("file_id") String fileId,
            @JsonProperty("file_unique_id") String fileUniqueId,
            @JsonProperty("file_name") String fileName,
            @JsonProperty("mime_type") String mimeType,
            @JsonProperty("file_size") Long fileSize) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Chat(Long id, String type, @JsonProperty("first_name") String firstName) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record User(Long id, @JsonProperty("first_name") String firstName) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BotUser(
            Long id, String username, @JsonProperty("first_name") String displayName) {
        public BotUser(Long id, String username) {
            this(id, username, username);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookInfo(String url) {}

    public record BotCommand(String command, String description) {}

    public sealed interface ReplyMarkup permits ReplyKeyboard, InlineKeyboard, RemoveKeyboard {}

    public record RemoveKeyboard(@JsonProperty("remove_keyboard") boolean removeKeyboard)
            implements ReplyMarkup {}

    public record InlineKeyboard(@JsonProperty("inline_keyboard") List<List<InlineButton>> rows)
            implements ReplyMarkup {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InlineButton(
            String text, @JsonProperty("callback_data") String data, String url) {
        public InlineButton {
            if ((data == null) == (url == null)
                    || data != null
                            && (data.isEmpty()
                                    || data.getBytes(StandardCharsets.UTF_8).length > 64))
                throw new IllegalArgumentException("Invalid inline button");
        }
    }

    public record ReplyKeyboard(
            List<List<String>> keyboard,
            @JsonProperty("resize_keyboard") boolean resizeKeyboard,
            @JsonProperty("one_time_keyboard") boolean oneTimeKeyboard,
            @JsonProperty("is_persistent") boolean persistent,
            @JsonProperty("input_field_placeholder") String inputFieldPlaceholder)
            implements ReplyMarkup {}

    public record SendMessageRequest(
            @JsonProperty("chat_id") Long chatId,
            String text,
            @JsonProperty("reply_markup") ReplyMarkup replyMarkup) {}

    public static Map<String, Object> args(Object... values) {
        var map = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < values.length; i += 2) map.put((String) values[i], values[i + 1]);
        return map;
    }
}

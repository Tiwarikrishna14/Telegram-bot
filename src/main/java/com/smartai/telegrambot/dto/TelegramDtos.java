package com.smartai.telegrambot.dto;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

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
    public record Update(@JsonProperty("update_id") Long updateId, Message message) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Message(
            @JsonProperty("message_id") Long messageId, Chat chat, User from, String text) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Chat(Long id, String type, @JsonProperty("first_name") String firstName) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record User(Long id, @JsonProperty("first_name") String firstName) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BotUser(Long id, @JsonProperty("username") String username) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookInfo(String url) {}

    public record BotCommand(String command, String description) {}

    public record ReplyKeyboard(
            List<List<String>> keyboard,
            @JsonProperty("resize_keyboard") boolean resizeKeyboard,
            @JsonProperty("one_time_keyboard") boolean oneTimeKeyboard,
            @JsonProperty("is_persistent") boolean persistent,
            @JsonProperty("input_field_placeholder") String inputFieldPlaceholder) {}

    public record SendMessageRequest(
            @JsonProperty("chat_id") Long chatId,
            String text,
            @JsonProperty("reply_markup") ReplyKeyboard replyMarkup) {}

    public static Map<String, Object> args(Object... values) {
        var map = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < values.length; i += 2) map.put((String) values[i], values[i + 1]);
        return map;
    }
}

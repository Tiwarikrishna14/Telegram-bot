package com.smartai.telegrambot.service;

import static com.smartai.telegrambot.dto.TelegramDtos.args;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.exception.TelegramApiException;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
public class TelegramApiService {
    private final RestClient client;
    private final TelegramProperties properties;
    private final ObjectMapper mapper;

    public TelegramApiService(
            RestClient telegramRestClient, TelegramProperties properties, ObjectMapper mapper) {
        this.client = telegramRestClient;
        this.properties = properties;
        this.mapper = mapper;
    }

    private <T> T call(String method, Map<String, Object> body, Class<T> resultType) {
        if (properties.getToken() == null || properties.getToken().isBlank())
            throw new TelegramApiException("Telegram bot token is not configured", null, null);
        try {
            ApiResponse<T> r =
                    client.post()
                            .uri(
                                    "https://api.telegram.org/bot{token}/{method}",
                                    properties.getToken(),
                                    method)
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(body)
                            .retrieve()
                            .body(
                                    new org.springframework.core.ParameterizedTypeReference<
                                            ApiResponse<T>>() {});
            if (r == null || !r.ok())
                throw new TelegramApiException(
                        "Telegram API request failed",
                        r == null ? null : r.errorCode(),
                        r == null || r.parameters() == null ? null : r.parameters().retryAfter());
            return resultType == Object.class
                    ? r.result()
                    : mapper.convertValue(r.result(), resultType);
        } catch (TelegramApiException e) {
            throw e;
        } catch (RestClientResponseException e) {
            Integer retryAfter = null;
            try {
                var response =
                        mapper.readValue(
                                e.getResponseBodyAsByteArray(),
                                new com.fasterxml.jackson.core.type.TypeReference<
                                        ApiResponse<Object>>() {});
                if (response.parameters() != null) retryAfter = response.parameters().retryAfter();
            } catch (Exception ignored) {
            }
            throw new TelegramApiException(
                    "Telegram API request failed", e.getStatusCode().value(), retryAfter);
        } catch (RestClientException e) {
            throw new TelegramApiException("Telegram API request failed", null, null);
        }
    }

    public BotUser getMe() {
        return call("getMe", Map.of(), BotUser.class);
    }

    public List<Update> getUpdates(long offset, int timeout, int limit) {
        Object result =
                call(
                        "getUpdates",
                        args("offset", offset, "timeout", timeout, "limit", limit),
                        Object.class);
        return result == null
                ? List.of()
                : mapper.convertValue(
                        result,
                        new com.fasterxml.jackson.core.type.TypeReference<List<Update>>() {});
    }

    public void sendMessage(SendMessageRequest r) {
        call(
                "sendMessage",
                args("chat_id", r.chatId(), "text", r.text(), "reply_markup", r.replyMarkup()),
                Object.class);
    }

    public void sendChatAction(Long chatId, String action) {
        call("sendChatAction", args("chat_id", chatId, "action", action), Object.class);
    }

    public void setWebhook(String url, String secret) {
        call(
                "setWebhook",
                args("url", url, "secret_token", secret, "drop_pending_updates", false),
                Object.class);
    }

    public void deleteWebhook() {
        call("deleteWebhook", args("drop_pending_updates", false), Object.class);
    }

    public WebhookInfo getWebhookInfo() {
        return call("getWebhookInfo", Map.of(), WebhookInfo.class);
    }

    public void setMyCommands(List<BotCommand> commands) {
        call("setMyCommands", args("commands", commands), Object.class);
    }

    public void answerCallbackQuery(String id) {
        call("answerCallbackQuery", args("callback_query_id", id), Object.class);
    }
}

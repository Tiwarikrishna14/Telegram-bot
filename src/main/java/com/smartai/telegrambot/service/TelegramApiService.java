package com.smartai.telegrambot.service;

import static com.smartai.telegrambot.dto.TelegramDtos.args;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.exception.TelegramApiException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
public class TelegramApiService {
    private final RestClient client;
    private final ObjectMapper mapper;
    private final LinkedHashMap<Long, BotLimit> limits = new LinkedHashMap<>(64, 0.75f, true);

    private static class BotLimit {
        private long next = System.nanoTime();
        private long blockedUntil = next;

        synchronized void acquire(String method) throws InterruptedException {
            long now = System.nanoTime();
            long cooldown = blockedUntil - now;
            if (cooldown > 0)
                throw new TelegramApiException(
                        "Telegram rate limit",
                        429,
                        (int) Math.ceil(cooldown / 1e9),
                        method,
                        "rate_limited");
            if (next > now) TimeUnit.NANOSECONDS.sleep(next - now);
            next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
        }

        synchronized void pause(int seconds) {
            blockedUntil =
                    Math.max(blockedUntil, System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds));
        }
    }

    private synchronized BotLimit limit(long botId) {
        var result = limits.computeIfAbsent(botId, key -> new BotLimit());
        if (limits.size() > 10000) limits.pollFirstEntry();
        return result;
    }

    public TelegramApiService(RestClient telegramRestClient, ObjectMapper mapper) {
        this.client = telegramRestClient;
        this.mapper = mapper;
    }

    private <T> T call(
            BotContext bot, String method, Map<String, Object> body, Class<T> resultType) {
        return call(bot.telegramBotId(), bot.token(), method, body, resultType);
    }

    private <T> T call(
            long botId,
            String token,
            String method,
            Map<String, Object> body,
            Class<T> resultType) {
        var limiter = limit(botId);
        try {
            for (int attempt = 1; ; attempt++) {
                limiter.acquire(method);
                try {
                    return request(token, method, body, resultType);
                } catch (TelegramApiException failure) {
                    boolean throttled = Integer.valueOf(429).equals(failure.getStatusCode());
                    int seconds =
                            failure.getRetryAfter() == null
                                    ? 1
                                    : Math.max(1, failure.getRetryAfter());
                    if (throttled) limiter.pause(seconds);
                    // Polling owns its backoff. An ambiguous send result must not duplicate a
                    // message.
                    if (attempt >= 3
                            || !failure.transientFailure()
                            || method.equals("sendChatAction")
                            || method.equals("getUpdates")
                            || (method.equals("sendMessage") && !throttled)
                            || (throttled && seconds > 3)) throw failure;
                    Thread.sleep(throttled ? seconds * 1000L : attempt * 200L);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new TelegramApiException(
                    "Telegram request interrupted", null, null, method, "interrupted");
        }
    }

    private <T> T request(
            String token, String method, Map<String, Object> body, Class<T> resultType) {
        if (token == null || token.isBlank())
            throw new TelegramApiException(
                    "Telegram bot token is not configured", null, null, method, "missing_token");
        try {
            ApiResponse<T> r =
                    client.post()
                            .uri("https://api.telegram.org/bot{token}/{method}", token, method)
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(body)
                            .retrieve()
                            .body(
                                    new org.springframework.core.ParameterizedTypeReference<
                                            ApiResponse<T>>() {});
            if (r == null || !r.ok()) throw failure(method, r == null ? null : r.errorCode(), r);
            return resultType == Object.class
                    ? r.result()
                    : mapper.convertValue(r.result(), resultType);

        } catch (RestClientResponseException e) {
            try {
                var response = mapper.readValue(e.getResponseBodyAsByteArray(), ApiResponse.class);
                throw failure(method, e.getStatusCode().value(), response);
            } catch (java.io.IOException malformedResponse) {
                throw new TelegramApiException(
                        "Invalid Telegram error response",
                        e.getStatusCode().value(),
                        null,
                        method,
                        "invalid_response");
            }
        } catch (IllegalArgumentException malformed) {
            throw new TelegramApiException(
                    "Invalid Telegram response", null, null, method, "invalid_response");
        } catch (RestClientException e) {
            throw new TelegramApiException(
                    "Telegram API request failed",
                    null,
                    null,
                    method,
                    e.getMostSpecificCause().getClass().getSimpleName());
        }
    }

    private TelegramApiException failure(String method, Integer status, ApiResponse<?> response) {
        Integer retry =
                response == null || response.parameters() == null
                        ? null
                        : response.parameters().retryAfter();
        String description = response == null ? null : response.description();
        // Telegram descriptions and transport exception messages may include credentials or user
        // data.
        String reason = response == null ? "empty_response" : "api_error";
        if (description != null) {
            if (description.contains("chat not found")) reason = "chat_not_found";
            else if (description.contains("blocked by the user")) reason = "bot_blocked";
            else if (description.contains("user is deactivated")) reason = "user_deactivated";
            else if (description.contains("can't initiate conversation"))
                reason = "chat_not_started";
            else if (description.contains("reply markup") || description.contains("reply keyboard"))
                reason = "invalid_keyboard";
            else if (description.contains("BUTTON_DATA_INVALID")) reason = "invalid_button_data";
            else if (description.contains("query is too old")) reason = "expired_callback";
        }
        if (description != null && Integer.valueOf(409).equals(status)) {
            if (description.contains("other getUpdates")) reason = "competing_poller";
            else if (description.contains("webhook")) reason = "webhook_active";
        }
        return new TelegramApiException(
                "Telegram API request failed", status, retry, method, reason);
    }

    public BotUser getMe(String token) {
        long id = 0;
        if (token != null && token.matches("[0-9]{1,18}:.*"))
            id = Long.parseLong(token.substring(0, token.indexOf(':')));
        return call(id, token, "getMe", Map.of(), BotUser.class);
    }

    public List<Update> getUpdates(BotContext bot, long offset, int timeout, int limit) {
        Object result =
                call(
                        bot,
                        "getUpdates",
                        args("offset", offset, "timeout", timeout, "limit", limit),
                        Object.class);
        if (result == null) return List.of();
        try {
            return mapper.convertValue(
                    result, new com.fasterxml.jackson.core.type.TypeReference<List<Update>>() {});
        } catch (IllegalArgumentException malformed) {
            throw new TelegramApiException(
                    "Invalid Telegram updates", null, null, "getUpdates", "invalid_response");
        }
    }

    public void sendMessage(BotContext bot, SendMessageRequest r) {
        var body = args("chat_id", r.chatId(), "text", r.text());
        if (r.replyMarkup() != null) body.put("reply_markup", r.replyMarkup());
        call(bot, "sendMessage", body, Object.class);
    }

    public void sendChatAction(BotContext bot, Long chatId, String action) {
        call(bot, "sendChatAction", args("chat_id", chatId, "action", action), Object.class);
    }

    public void setWebhook(BotContext bot, String url) {
        call(
                bot,
                "setWebhook",
                args(
                        "url",
                        url,
                        "secret_token",
                        bot.webhookSecret(),
                        "drop_pending_updates",
                        false),
                Object.class);
    }

    public void deleteWebhook(BotContext bot) {
        call(bot, "deleteWebhook", args("drop_pending_updates", false), Object.class);
    }

    public WebhookInfo getWebhookInfo(BotContext bot) {
        return call(bot, "getWebhookInfo", Map.of(), WebhookInfo.class);
    }

    public void setMyCommands(BotContext bot, List<BotCommand> commands) {
        call(bot, "setMyCommands", args("commands", commands), Object.class);
    }

    public void setMyName(BotContext bot, String name) {
        call(bot, "setMyName", args("name", name), Object.class);
    }

    public void setMyDescription(BotContext bot, String description) {
        call(bot, "setMyDescription", args("description", description), Object.class);
    }

    public void setMyShortDescription(BotContext bot, String description) {
        call(bot, "setMyShortDescription", args("short_description", description), Object.class);
    }

    public void deleteMessage(BotContext bot, long chatId, long messageId) {
        call(bot, "deleteMessage", args("chat_id", chatId, "message_id", messageId), Object.class);
    }

    public void answerCallbackQuery(BotContext bot, String id) {
        call(bot, "answerCallbackQuery", args("callback_query_id", id), Object.class);
    }
}

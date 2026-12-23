package com.smartai.telegrambot.feature.calling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartai.telegrambot.feature.groupsearch.tdlib.TdLibClient;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;

final class TelegramCall implements Consumer<JsonNode> {
    enum Outcome {
        DECLINED,
        UNANSWERED,
        DISCONNECTED,
        HUNG_UP,
        DISCARDED,
        TIMEOUT,
        ERROR,
        AUDIO_SOURCE_ENDED
    }

    private final TdLibClient client;
    private final long recipient;
    private final BlockingQueue<JsonNode> events = new ArrayBlockingQueue<>(128);
    private final CompletableFuture<Void> consent = new CompletableFuture<>();
    private volatile String challenge;
    private boolean confirmed;
    private volatile boolean failed;
    private volatile boolean dialing;
    private volatile int callId;
    private volatile long answeredAt;
    private volatile boolean terminal;
    private volatile boolean stopped;

    TelegramCall(TdLibClient client, long recipient) {
        this.client = client;
        this.recipient = recipient;
    }

    private static ObjectNode request(String method) {
        return JsonNodeFactory.instance.objectNode().put("@type", method);
    }

    void resolve(String username) {
        if (!username.matches("[a-zA-Z][a-zA-Z0-9_]{0,31}") || recipient <= 0)
            throw new IllegalArgumentException("Invalid recipient");
        var chat = client.execute(request("searchPublicChat").put("username", username)).join();
        var type = chat.path("type");
        if (!type.path("@type").asText().equals("chatTypePrivate")
                || type.path("user_id").asLong() != recipient
                || chat.path("id").asLong() != recipient)
            throw new SecurityException("Recipient mismatch");
        var user = client.execute(request("getUser").put("user_id", recipient)).join();
        boolean matches = false;
        for (var name : user.path("usernames").path("active_usernames"))
            if (username.equalsIgnoreCase(name.asText())) matches = true;
        if (!matches
                || user.path("id").asLong() != recipient
                || !"userTypeRegular".equals(user.path("type").path("@type").asText()))
            throw new SecurityException("Recipient mismatch");
        var info = client.execute(request("getUserFullInfo").put("user_id", recipient)).join();
        if (!info.path("can_be_called").asBoolean()
                || info.path("has_private_calls").asBoolean(true))
            throw new SecurityException("Calling unavailable");
    }

    String beginConsent() {
        challenge = "I consent to one test call " + UUID.randomUUID();
        return challenge;
    }

    void awaitConsentFor(long millis)
            throws InterruptedException, ExecutionException, TimeoutException {
        try {
            consent.get(millis, TimeUnit.MILLISECONDS);
            confirmed = true;
        } finally {
            challenge = null;
        }
    }

    @Override
    public void accept(JsonNode event) {
        String type = event.path("@type").asText();
        String expected = challenge;
        if (expected != null && type.equals("updateNewMessage")) {
            var message = event.path("message");
            var sender = message.path("sender_id");
            var content = message.path("content");
            if (message.path("chat_id").asLong() == recipient
                    && !message.path("is_outgoing").asBoolean(true)
                    && sender.path("@type").asText().equals("messageSenderUser")
                    && sender.path("user_id").asLong() == recipient
                    && !message.hasNonNull("forward_info")
                    && content.path("@type").asText().equals("messageText")
                    && expected.equals(content.path("text").path("text").asText()))
                consent.complete(null);
        }
        if (!dialing) return;
        if (type.equals("updateCall")) {
            var call = event.path("call");
            if (!call.path("is_outgoing").asBoolean() || call.path("user_id").asLong() != recipient)
                return;
        } else if (!type.equals("updateNewCallSignalingData")) return;
        if (!events.offer(event)) failed = true;
    }

    synchronized void dial(ObjectNode protocol) {
        if (stopped || dialing || !confirmed || challenge != null)
            throw new SecurityException("Fresh consent required");
        dialing = true;
        var command = request("createCall").put("user_id", recipient).put("is_video", false);
        command.set("protocol", protocol);
        var response = client.execute(command).join();
        callId = response.path("id").asInt();
        if (callId <= 0) throw new IllegalStateException("Call ID unavailable");
    }

    Outcome monitor(CallMedia media, long deadline) throws InterruptedException, IOException {

        long finishAt = Long.MAX_VALUE;
        boolean ready = false, connected = false, delivered = false;
        while (System.nanoTime() < deadline) {
            if (stopped || failed || !client.isReady() || media.failed()) return Outcome.ERROR;
            if (media.connected() && !connected) {
                connected = true;
                System.out.println("Media transport connected");
            }
            if (connected && media.ended() && finishAt == Long.MAX_VALUE)
                finishAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            if (System.nanoTime() >= finishAt) return Outcome.AUDIO_SOURCE_ENDED;
            byte[] packet;
            while ((packet = media.nextSignal()) != null) {
                client.execute(
                                request("sendCallSignalingData")
                                        .put("call_id", callId)
                                        .put("data", packet))
                        .whenComplete(
                                (result, error) -> {
                                    if (error != null) failed = true;
                                });
            }
            JsonNode event = events.poll(25, TimeUnit.MILLISECONDS);
            if (event == null) continue;
            if (event.path("@type").asText().equals("updateNewCallSignalingData")) {
                if (event.path("call_id").asInt() == callId)
                    media.receive(event.path("data").binaryValue());
                continue;
            }
            var call = event.path("call");
            if (call.path("id").asInt() != callId) continue;
            var state = call.path("state");
            switch (state.path("@type").asText()) {
                case "callStatePending" -> {
                    if (state.path("is_received").asBoolean() && !delivered) {
                        delivered = true;
                        System.out.println("Telegram reports receipt. Confirm ringing separately.");
                    }
                }
                case "callStateExchangingKeys" -> answered();
                case "callStateReady" -> {
                    answered();
                    if (!ready) {
                        ready = true;
                        media.connect(state);
                    }
                }
                case "callStateDiscarded" -> {
                    terminal = true;
                    return switch (state.path("reason").path("@type").asText()) {
                        case "callDiscardReasonDeclined" -> Outcome.DECLINED;
                        case "callDiscardReasonMissed" -> Outcome.UNANSWERED;
                        case "callDiscardReasonDisconnected" -> Outcome.DISCONNECTED;
                        case "callDiscardReasonHungUp" -> Outcome.HUNG_UP;
                        default -> Outcome.DISCARDED;
                    };
                }
                case "callStateError" -> {
                    terminal = true;
                    return state.path("error").path("code").asInt() == 4005000
                            ? Outcome.UNANSWERED
                            : Outcome.ERROR;
                }
                case "callStateHangingUp" -> {}
                default -> {
                    return Outcome.ERROR;
                }
            }
        }
        return Outcome.TIMEOUT;
    }

    private void answered() {
        if (answeredAt == 0) {
            answeredAt = System.nanoTime();
            System.out.println("Telegram reports answer");
        }
    }

    synchronized void stop() {
        if (stopped) return;
        stopped = true;
        if (terminal || callId <= 0) return;
        long seconds =
                answeredAt == 0
                        ? 0
                        : TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - answeredAt);
        client.execute(
                        request("discardCall")
                                .put("call_id", callId)
                                .put("duration", seconds)
                                .put("is_disconnected", failed)
                                .put("is_video", false)
                                .put("invite_link", "")
                                .put("connection_id", "0"))
                .join();
        System.out.println("Discard request acknowledged");
    }
}

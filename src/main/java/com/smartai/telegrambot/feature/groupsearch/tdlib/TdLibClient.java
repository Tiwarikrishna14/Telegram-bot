package com.smartai.telegrambot.feature.groupsearch.tdlib;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartai.telegrambot.exception.TelegramApiException;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(TdLibProperties.class)
public class TdLibClient {
    private static final Logger log = LoggerFactory.getLogger(TdLibClient.class);
    private static final Pattern RETRY_DELAY =
            Pattern.compile("(?i)(?:retry after |FLOOD_(?:PREMIUM_)?WAIT_)([0-9]{1,10})");
    private volatile long retryAtMillis;
    private final TdLibProperties config;
    private final ObjectMapper mapper;
    private final Function<String, TdJson> loader;
    private final Function<String, char[]> prompt;
    private final ArrayBlockingQueue<Request> outgoing = new ArrayBlockingQueue<>(32);
    private final Map<Long, CompletableFuture<JsonNode>> pending = new HashMap<>();

    private record Request(ObjectNode body, CompletableFuture<JsonNode> result) {}

    private final CompletableFuture<Long> authorizedUser = new CompletableFuture<>();
    private Consumer<JsonNode> updates;
    private Thread worker;
    private volatile boolean stopping;
    private volatile boolean ready;
    private TdJson library;
    private int clientId;
    private long sequence;
    private long timeoutMillis;
    private boolean versionVerified;
    private boolean closed;
    private String state = "";
    private ObjectNode parameters;
    private FutureTask<ObjectNode> input;

    @Autowired
    public TdLibClient(TdLibProperties config, ObjectMapper mapper) {
        this(
                config,
                mapper,
                TdJson::load,
                label -> {
                    var console = System.console();
                    if (console == null)
                        throw new IllegalStateException("Operator console required");
                    return console.readPassword("TDLib %s: ", label);
                });
    }

    TdLibClient(
            TdLibProperties config,
            ObjectMapper mapper,
            Function<String, TdJson> loader,
            Function<String, char[]> prompt) {
        this.config = config;
        this.mapper = mapper;
        this.loader = loader;
        this.prompt = prompt;
    }

    @EventListener(ApplicationReadyEvent.class)
    synchronized void start() {
        if (config.enabled() && worker == null && !stopping)
            worker = Thread.ofPlatform().daemon().name("tdlib-session").start(this::run);
    }

    // Only for a standalone operator process. td_receive has one owner per process.
    public synchronized CompletionStage<Long> open(Consumer<JsonNode> listener) {
        if (!config.enabled() || worker != null || stopping) throw unavailable();
        updates = listener;
        start();
        return authorizedUser.minimalCompletionStage();
    }

    public static void verifyLibrary(String path) throws IOException {
        var lib = TdJson.load(path);
        var version = lib.td_execute("{\"@type\":\"getOption\",\"name\":\"version\"}");
        if (!"1.8.72".equals(new ObjectMapper().readTree(version).path("value").asText()))
            throw new IllegalStateException("Unexpected TDLib version");
    }

    public long retryAtMillis() {
        return retryAtMillis;
    }

    public boolean isReady() {
        return ready && !stopping;
    }

    public synchronized CompletableFuture<JsonNode> execute(ObjectNode query) {
        if (!isReady()) return CompletableFuture.failedFuture(unavailable());
        if (retryAtMillis > System.currentTimeMillis())
            return CompletableFuture.failedFuture(floodWait());
        var result = new CompletableFuture<JsonNode>();
        if (!outgoing.offer(new Request(query.deepCopy(), result)))
            return CompletableFuture.failedFuture(
                    new RejectedExecutionException("TDLib queue full"));
        return result.orTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("TDLib provider unavailable");
    }

    private void run() {
        try {
            timeoutMillis = config.timeoutMillis();
            parameters = config.parameters();
            Path lockPath = Path.of(config.sessionDirectory(), ".session.lock");
            try (var channel =
                            FileChannel.open(
                                    lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("TDLib session in use");
                library = loader.apply(config.nativeLibrary());
                library.td_execute(
                        "{\"@type\":\"setLogVerbosityLevel\",\"new_verbosity_level\":0}");
                clientId = library.td_create_client_id();
                try {
                    runSession();
                } finally {
                    stopRequests();
                    closeSession();
                }
            }
        } catch (Exception | LinkageError e) {
            fail("Session unavailable (" + e.getClass().getSimpleName() + ")");
        } finally {
            parameters = null;
            authorizedUser.completeExceptionally(unavailable());
        }
    }

    private void runSession() throws IOException, InterruptedException, ExecutionException {
        send(method("getOption").put("name", "version"))
                .thenAccept(
                        version -> {
                            if (!"1.8.72".equals(version.path("value").asText())) {
                                fail("Unexpected TDLib version");
                                return;
                            }
                            versionVerified = true;
                            if ("authorizationStateWaitTdlibParameters".equals(state))
                                submitParameters();
                        });
        while (!stopping) {
            receive();
            pending.values().removeIf(CompletableFuture::isDone);
            if (input != null && input.isDone()) {
                var response = input.get();
                input = null;
                if (!stopping) send(response);
            }
            while (isReady() && pending.size() < 32) {
                Request request = outgoing.poll();
                if (request == null) break;
                if (request.result().isDone()) continue;
                if (retryAtMillis > System.currentTimeMillis())
                    request.result().completeExceptionally(floodWait());
                else dispatch(request.body(), request.result());
            }
        }
    }

    private void submitParameters() {
        send(parameters);
        parameters = null;
    }

    private ObjectNode method(String name) {
        return mapper.createObjectNode().put("@type", name);
    }

    private CompletableFuture<JsonNode> send(ObjectNode command) {
        var result = new CompletableFuture<JsonNode>();
        String operation = command.path("@type").asText();
        dispatch(command, result);
        result.orTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                .whenComplete(
                        (value, error) -> {
                            if (error == null || stopping) return;
                            if (error instanceof TimeoutException) {
                                fail(operation + " timed out after " + timeoutMillis + " ms");
                            } else if (error instanceof TelegramApiException api) {
                                String detail =
                                        api.getRetryAfter() == null
                                                ? api.getReason()
                                                : "wait at least "
                                                        + api.getRetryAfter()
                                                        + " seconds";
                                fail(
                                        operation
                                                + " failed ("
                                                + api.getStatusCode()
                                                + ", "
                                                + detail
                                                + ")");
                            } else {
                                fail(operation + " failed");
                            }
                        });
        return result;
    }

    private void dispatch(ObjectNode command, CompletableFuture<JsonNode> result) {
        pending.put(++sequence, result);
        library.td_send(clientId, command.put("@extra", sequence).toString());
    }

    private void receive() throws IOException {
        String json = library.td_receive(0.05);
        if (json == null) return;
        JsonNode event = mapper.readTree(json);
        if (event.path("@client_id").asInt() != clientId) return;
        String type = event.path("@type").asText();
        if ("updateAuthorizationState".equals(type)) {
            transition(event.path("authorization_state").path("@type").asText());
            return;
        }
        if (updates != null && ready && type.startsWith("update")) {
            updates.accept(event);
            return;
        }
        var result = pending.remove(event.path("@extra").asLong());
        if ("error".equals(type)) {
            // Late errors still apply to the shared session after a caller times out.
            var error = requestError(event);
            if (result != null) result.completeExceptionally(error);
        } else if (result != null) result.complete(event);
    }

    private TelegramApiException requestError(JsonNode event) {
        int code = event.path("code").asInt();
        if (code == 429 || code == 420) {
            var delay = RETRY_DELAY.matcher(event.path("message").asText());
            long seconds = delay.find() ? Math.max(1, Long.parseLong(delay.group(1))) : 60;
            retryAtMillis = Math.max(retryAtMillis, System.currentTimeMillis() + seconds * 1000);
            return floodWait();
        }
        if (code == 401) fail("User authorization lost");
        // Only known identifiers are safe to log. Telegram may include input in other messages.
        String message = event.path("message").asText();
        String reason =
                switch (message) {
                    case "API_ID_INVALID",
                            "API_ID_PUBLISHED_FLOOD",
                            "AUTH_RESTART",
                            "PHONE_NUMBER_INVALID",
                            "PHONE_NUMBER_BANNED",
                            "PHONE_NUMBER_FLOOD",
                            "PHONE_PASSWORD_FLOOD",
                            "PHONE_CODE_EMPTY",
                            "PHONE_CODE_INVALID",
                            "PHONE_CODE_EXPIRED",
                            "PASSWORD_HASH_INVALID",
                            "UPDATE_APP_TO_LOGIN",
                            "SMS_CODE_CREATE_FAILED",
                            "PHONE_NUMBER_UNOCCUPIED",
                            "PHONE_NUMBER_APP_SIGNUP_FORBIDDEN" ->
                            message;
                    default -> "unrecognized TDLib error";
                };
        return new TelegramApiException("TDLib error " + code, code, null, "tdlib", reason);
    }

    private TelegramApiException floodWait() {
        long seconds = Math.max(1, (retryAtMillis - System.currentTimeMillis() + 999) / 1000);
        return new TelegramApiException(
                "TDLib rate limited", 429, (int) Math.min(Integer.MAX_VALUE, seconds));
    }

    private void transition(String next) {
        if (next.equals(state)) return;
        boolean readyBeforeTransition = "authorizationStateReady".equals(state);
        state = next;
        ready = false;
        if ("authorizationStateClosed".equals(state)) {
            closed = true;
            stopping = true;
        }
        if (stopping) return;
        if ("authorizationStateLoggingOut".equals(next)
                || "authorizationStateClosing".equals(next)) {
            stopping = true;
            return;
        }
        if (readyBeforeTransition || input != null) {
            fail("Authorization interrupted");
            return;
        }
        switch (state) {
            case "authorizationStateWaitTdlibParameters" -> {
                if (versionVerified) submitParameters();
            }
            case "authorizationStateWaitPhoneNumber" ->
                    ask("phone number", "setAuthenticationPhoneNumber", "phone_number");
            case "authorizationStateWaitCode" ->
                    ask("login code", "checkAuthenticationCode", "code");
            case "authorizationStateWaitPassword" ->
                    ask("two-step password", "checkAuthenticationPassword", "password");
            case "authorizationStateReady" ->
                    send(method("getMe"))
                            .thenAccept(
                                    user -> {
                                        if ("userTypeRegular"
                                                .equals(user.path("type").path("@type").asText())) {
                                            ready = true;
                                            authorizedUser.complete(user.path("id").asLong());
                                            log.info("TDLib user session ready");
                                        } else fail("Authorized user account required");
                                    });
            case "authorizationStateWaitEmailAddress",
                    "authorizationStateWaitEmailCode",
                    "authorizationStateWaitOtherDeviceConfirmation",
                    "authorizationStateWaitPremiumPurchase",
                    "authorizationStateWaitRegistration" ->
                    fail("Unsupported authorization state " + state);
            default -> fail("Unknown authorization state");
        }
    }

    private void ask(String label, String command, String field) {
        if (!config.interactive()) {
            fail("Operator authentication required");
            return;
        }
        input =
                new FutureTask<>(
                        () -> {
                            char[] secret = prompt.apply(label);
                            if (secret == null || secret.length == 0) throw unavailable();
                            try {
                                return method(command).put(field, new String(secret));
                            } finally {
                                Arrays.fill(secret, '\0');
                            }
                        });
        Thread.ofPlatform().daemon().name("tdlib-operator").start(input);
    }

    private void fail(String reason) {
        stopping = true;
        log.warn("TDLib disabled for this run. {}", reason);
    }

    private void stopRequests() {
        synchronized (this) {
            stopping = true;
        }
        if (input != null) input.cancel(true);
        outgoing.forEach(request -> request.result().completeExceptionally(unavailable()));
        outgoing.clear();
        pending.values().forEach(result -> result.completeExceptionally(unavailable()));
        pending.clear();
    }

    private void closeSession() throws IOException {
        if (closed) return;
        if (!"authorizationStateClosing".equals(state))
            library.td_send(clientId, method("close").toString());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!closed && System.nanoTime() < deadline) receive();
        if (!closed) log.warn("TDLib close confirmation timed out");
    }

    @PreDestroy
    public void shutdown() {
        Thread thread;
        synchronized (this) {
            stopping = true;
            thread = worker;
        }
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(6000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}

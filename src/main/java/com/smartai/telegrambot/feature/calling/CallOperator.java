package com.smartai.telegrambot.feature.calling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartai.telegrambot.feature.groupsearch.tdlib.TdLibClient;
import com.smartai.telegrambot.feature.groupsearch.tdlib.TdLibProperties;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class CallOperator {
    private static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name);
        return value;
    }

    private static long userId(String name) {
        String value = required(name);
        if (!value.matches("[1-9][0-9]{0,15}"))
            throw new IllegalArgumentException("Expected a Telegram user ID");
        return Long.parseLong(value);
    }

    public static void main(String[] args) {
        try {
            if (args.length != 1
                    || !Set.of("smoke", "identity", "authorize", "check", "call").contains(args[0]))
                throw new IllegalArgumentException(
                        "Expected smoke, identity, authorize, check or call");
            run(args[0]);
        } catch (Exception | LinkageError e) {
            System.err.println(
                    "FAIL operator run ("
                            + e.getClass().getSimpleName()
                            + "). No automatic retry.");
            System.exit(1);
        }
    }

    static Path session(Path home) throws IOException {
        if (!home.isAbsolute()
                || !Files.getPosixFilePermissions(home)
                        .equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException("Private absolute home required");
        for (String name : Set.of("session.key", "api-hash")) {
            var file = home.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !Files.getPosixFilePermissions(file)
                            .equals(PosixFilePermissions.fromString("rw-------")))
                throw new IOException("Protected secrets required");
        }
        Path session = home.resolve("voice-session");
        if (!Files.exists(session)) {
            Files.createDirectory(
                    session,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
            Files.createFile(session.resolve(".calling-only"));
        }
        if (Files.isSymbolicLink(session)
                || !Files.isRegularFile(
                        session.resolve(".calling-only"), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Dedicated session required");
        return session;
    }

    private static void rejectSharedPath(Path file, String variable) throws IOException {
        String path = System.getenv(variable);
        if (path != null
                && !path.isBlank()
                && Files.exists(Path.of(path))
                && Files.isSameFile(file, Path.of(path)))
            throw new IOException("Separate calling storage required");
    }

    private static void run(String mode) throws Exception {
        String td = required("CALL_TDJSON");
        if (mode.equals("smoke")) {
            TdLibClient.verifyLibrary(td);
            System.out.println("PASS TDLib 1.8.72");
            MediaSmoke.run(Ntg.load(Path.of(required("CALL_NTG"))));
            return;
        }
        boolean dial = mode.equals("call");
        boolean identity = mode.equals("identity");
        boolean authorize = identity || mode.equals("authorize");
        if (identity && System.console() == null)
            throw new SecurityException("Private terminal required");
        if (dial && (!"true".equals(System.getenv("CALL_ENABLED")) || System.console() == null))
            throw new SecurityException("Live calls disabled");
        Path home = Path.of(required("CALL_HOME")).toRealPath();
        long account = identity ? 0 : userId("CALL_ACCOUNT_ID");
        long recipient = authorize ? 0 : userId("CALL_RECIPIENT_ID");
        if (!authorize && recipient == account) throw new SecurityException("Invalid account");
        var session = session(home);
        rejectSharedPath(session, "TDLIB_SESSION_DIR");
        rejectSharedPath(home.resolve("session.key"), "TDLIB_DATABASE_KEY_FILE");
        var config =
                new TdLibProperties(
                        true,
                        required("CALL_API_ID"),
                        Files.readString(home.resolve("api-hash")).strip(),
                        session.toString(),
                        home.resolve("session.key").toString(),
                        "10s",
                        td,
                        authorize);
        var client = new TdLibClient(config, new ObjectMapper());
        var call = new TelegramCall(client, recipient);
        var guard = home.resolve("next-at");
        if (Files.exists(guard)
                && Long.parseLong(Files.readString(guard)) > System.currentTimeMillis())
            throw new IllegalStateException("Cooldown active");
        var closed = new CountDownLatch(1);
        Thread hook =
                new Thread(
                        () -> {
                            try {
                                call.stop();
                            } finally {
                                client.shutdown();
                                try {
                                    closed.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        });
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            System.out.println("Checking dedicated account");
            long actual =
                    client.open(call)
                            .toCompletableFuture()
                            .get(authorize ? 300 : 45, TimeUnit.SECONDS);
            if (identity) {
                System.console().printf("Private Telegram user ID for this session: %d%n", actual);
                return;
            }
            if (actual != account) throw new SecurityException("Calling account mismatch");
            System.out.println("PASS authorized account matches configured caller");
            if (!authorize) {
                call.resolve(required("CALL_RECIPIENT_USERNAME"));
                System.out.println("PASS recipient identity and call permissions");
            }
            if (dial) attempt(call, guard);
        } finally {
            try {
                if (client.retryAtMillis() > System.currentTimeMillis())
                    Files.writeString(
                            guard,
                            Long.toString(
                                    Math.max(
                                            client.retryAtMillis(),
                                            System.currentTimeMillis() + 60000)));
            } finally {
                client.shutdown();
                closed.countDown();
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException shuttingDown) {
                    // Shutdown has already started and the hook will run.
                }
            }
        }
    }

    private static void attempt(TelegramCall call, Path guard) throws Exception {
        int seconds = Integer.parseInt(System.getenv().getOrDefault("CALL_TIMEOUT_SECONDS", "45"));
        if (seconds < 10 || seconds > 120)
            throw new IllegalArgumentException("Timeout out of bounds");
        String username = required("CALL_RECIPIENT_USERNAME");

        var lib = Ntg.load(Path.of(required("CALL_NTG")));
        var protocol = CallMedia.protocol(lib);
        var console = System.console();
        if (!("CALL @" + username)
                .equals(
                        console.readLine(
                                "Approve one real test call (up to %d seconds). Type CALL @%s or cancel: ",
                                seconds, username)))
            throw new SecurityException("Approval required");
        String challenge = call.beginConsent();
        console.printf(
                "Ask the recipient to send this exact private text to the caller within two minutes:%n%s%n",
                challenge);
        call.awaitConsentFor(120_000);
        var tone = Files.createTempFile("call-tone-", ".pcm");
        try {
            CallMedia.writeTone(tone);
            try (var media = new CallMedia(lib, userId("CALL_RECIPIENT_ID"), tone)) {
                Files.writeString(guard, Long.toString(System.currentTimeMillis() + 60000));
                try {
                    long deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
                    call.dial(protocol);
                    var outcome = call.monitor(media, deadline);
                    System.out.println("Outcome " + outcome);
                    if (outcome == TelegramCall.Outcome.ERROR)
                        throw new IllegalStateException("Call failed");
                } finally {
                    call.stop();
                }
            }
        } finally {
            Files.deleteIfExists(tone);
        }
    }
}

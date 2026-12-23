package com.smartai.telegrambot.feature.groupsearch.tdlib;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartai.telegrambot.exception.TelegramApiException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

class TdLibClientTest {
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final BlockingQueue<JsonNode> sent = new LinkedBlockingQueue<>();
    private final TdJson nativeApi =
            mock(TdJson.class, withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private TdLibClient client;

    @AfterEach
    void shutdown() {
        if (client != null) client.shutdown();
    }

    private TdLibProperties config(boolean enabled, boolean interactive, String timeout)
            throws Exception {
        Path key = Files.write(directory.resolve("key"), new byte[32]);
        return new TdLibProperties(
                enabled,
                "123",
                "mock-hash",
                directory.resolve("session").toString(),
                key.toString(),
                timeout,
                "mock",
                interactive);
    }

    private ObjectNode type(String name) {
        return mapper.createObjectNode().put("@type", name);
    }

    private void state(String name) {
        events.add(
                type("updateAuthorizationState")
                        .put("@client_id", 1)
                        .set("authorization_state", type("authorizationState" + name))
                        .toString());
    }

    private void reply(JsonNode request, ObjectNode response) {
        events.add(
                response.put("@client_id", 1)
                        .put("@extra", request.path("@extra").asLong())
                        .toString());
    }

    private JsonNode expect(String method) throws Exception {
        var request = sent.poll(3, TimeUnit.SECONDS);
        assertThat(request).isNotNull();
        assertThat(request.path("@type").asText()).isEqualTo(method);
        return request;
    }

    private void start(boolean interactive, String timeout, Function<String, char[]> prompt)
            throws Exception {
        prepare(interactive, timeout, prompt);
        client.start();
        client.start();
    }

    private void prepare(boolean interactive, String timeout, Function<String, char[]> prompt)
            throws Exception {
        when(nativeApi.td_create_client_id()).thenReturn(1);
        when(nativeApi.td_receive(anyDouble()))
                .thenAnswer(call -> events.poll(5, TimeUnit.MILLISECONDS));
        doAnswer(
                        call -> {
                            JsonNode request = mapper.readTree((String) call.getArgument(1));
                            sent.add(request);
                            if (request.path("@type").asText().equals("close")) {
                                state("Closing");
                                state("Closed");
                            }
                            return null;
                        })
                .when(nativeApi)
                .td_send(eq(1), anyString());
        client =
                new TdLibClient(
                        config(true, interactive, timeout), mapper, path -> nativeApi, prompt);
    }

    @Test
    void standaloneOperatorPinsIdentityAndReceivesUpdatesAfterReady() throws Exception {
        prepare(
                false,
                "5s",
                label -> {
                    throw new AssertionError();
                });
        BlockingQueue<JsonNode> updates = new LinkedBlockingQueue<>();
        var identity = client.open(updates::add).toCompletableFuture();
        reply(expect("getOption"), type("optionValueString").put("value", "1.8.72"));
        events.add(type("updateCall").put("@client_id", 1).toString());
        state("Ready");
        reply(expect("getMe"), type("user").put("id", 57).set("type", type("userTypeRegular")));
        assertThat(identity.get(3, TimeUnit.SECONDS)).isEqualTo(57);
        events.add(type("updateNewCallSignalingData").put("@client_id", 1).toString());
        assertThat(updates.poll(3, TimeUnit.SECONDS).path("@type").asText())
                .isEqualTo("updateNewCallSignalingData");
        assertThatThrownBy(() -> client.open(updates::add))
                .isInstanceOf(IllegalStateException.class);
    }

    private void initialize(boolean interactive, String timeout, Function<String, char[]> prompt)
            throws Exception {
        start(interactive, timeout, prompt);
        reply(expect("getOption"), type("optionValueString").put("value", "1.8.72"));
        state("WaitTdlibParameters");
        var init = expect("setTdlibParameters");
        assertThat(init.path("database_encryption_key").binaryValue()).hasSize(32);
        assertThat(init.path("api_id").asInt()).isEqualTo(123);
        assertThat(init.path("database_directory").asText())
                .isEqualTo(directory.resolve("session").toString());
        reply(init, type("ok"));
    }

    private void ready() throws Exception {
        state("Ready");
        reply(expect("getMe"), type("user").set("type", type("userTypeRegular")));
        await().until(client::isReady);
    }

    @Test
    void operatorLoginAndCorrelatedAsyncRequests() throws Exception {
        initialize(true, "5s", label -> label.toCharArray());
        state("WaitPhoneNumber");
        state("WaitPhoneNumber");
        var phone = expect("setAuthenticationPhoneNumber");
        assertThat(phone.path("phone_number").asText()).isEqualTo("phone number");
        reply(phone, type("ok"));
        state("WaitCode");
        var code = expect("checkAuthenticationCode");
        assertThat(code.path("code").asText()).isEqualTo("login code");
        reply(code, type("ok"));
        state("WaitPassword");
        var password = expect("checkAuthenticationPassword");
        assertThat(password.path("password").asText()).isEqualTo("two-step password");
        reply(password, type("ok"));
        ready();
        var first = client.execute(type("getMe"));
        var second = client.execute(type("getMe"));
        var a = expect("getMe");
        var b = expect("getMe");
        reply(b, type("user").put("id", 2));
        reply(a, type("user").put("id", 1));
        assertThat(first.get(2, TimeUnit.SECONDS).path("id").asInt()).isOne();
        assertThat(second.get(2, TimeUnit.SECONDS).path("id").asInt()).isEqualTo(2);
        verify(nativeApi).td_create_client_id();
    }

    @Test
    void disabledNeverLoadsNativeLibrary() throws Exception {
        client =
                new TdLibClient(
                        config(false, false, "1s"),
                        mapper,
                        path -> {
                            throw new AssertionError();
                        },
                        null);
        client.start();
        assertUnavailable();
    }

    private void assertUnavailable() {
        assertThat(client.isReady()).isFalse();
        assertThat(client.execute(type("getMe"))).isCompletedExceptionally();
    }

    @Test
    void nativeFailureStaysLocal() throws Exception {
        var attempted = new CountDownLatch(1);
        client =
                new TdLibClient(
                        config(true, false, "1s"),
                        mapper,
                        path -> {
                            attempted.countDown();
                            throw new UnsatisfiedLinkError();
                        },
                        null);
        client.start();
        assertThat(attempted.await(2, TimeUnit.SECONDS)).isTrue();
        client.shutdown();
        assertUnavailable();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "WaitPhoneNumber",
                "WaitEmailAddress",
                "WaitEmailCode",
                "WaitOtherDeviceConfirmation",
                "WaitPremiumPurchase",
                "WaitRegistration",
                "Unexpected"
            })
    void unattendedOrUnsupportedLoginClosesOnce(String next) throws Exception {
        initialize(false, "2s", null);
        state(next);
        expect("close");
        client.shutdown();
        assertUnavailable();
        assertThat(sent).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "PHONE_NUMBER_INVALID",
                "sensitive input",
                "Too Many Requests: retry after 120"
            })
    @ExtendWith(OutputCaptureExtension.class)
    void phoneFailureLogsOnlySafeDetails(String message, CapturedOutput output) throws Exception {
        initialize(true, "2s", label -> "private-phone".toCharArray());
        state("WaitPhoneNumber");
        boolean limited = message.startsWith("Too Many");
        reply(
                expect("setAuthenticationPhoneNumber"),
                type("error").put("code", limited ? 429 : 400).put("message", message));
        expect("close");
        String expected =
                limited
                        ? "wait at least 120 seconds"
                        : message.equals("PHONE_NUMBER_INVALID")
                                ? message
                                : "unrecognized TDLib error";
        assertThat(output.getAll())
                .contains("setAuthenticationPhoneNumber failed", expected)
                .doesNotContain("private-phone", "sensitive input", "mock-hash");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void phoneTimeoutNamesTheRequest(CapturedOutput output) throws Exception {
        initialize(true, "500ms", label -> "private-phone".toCharArray());
        state("WaitPhoneNumber");
        expect("setAuthenticationPhoneNumber");
        expect("close");
        await().untilAsserted(
                        () ->
                                assertThat(output.getAll())
                                        .contains(
                                                "setAuthenticationPhoneNumber timed out after 500 ms")
                                        .doesNotContain("private-phone"));
    }

    @Test
    void rejectedCodeDoesNotRetry() throws Exception {
        initialize(true, "2s", label -> "mock".toCharArray());
        state("WaitCode");
        reply(expect("checkAuthenticationCode"), type("error").put("code", 400));
        expect("close");
        assertUnavailable();
    }

    @Test
    void botSessionIsUnavailable() throws Exception {
        initialize(false, "2s", null);
        state("Ready");
        reply(expect("getMe"), type("user").set("type", type("userTypeBot")));
        expect("close");
        assertUnavailable();
    }

    @Test
    void restoredSessionTimesOutRequestsAndFailsOutstandingWorkOnShutdown() throws Exception {
        initialize(false, "500ms", null);
        ready();
        var slow = client.execute(type("getMe"));
        expect("getMe");
        assertThatThrownBy(() -> slow.get(2, TimeUnit.SECONDS))
                .hasCauseInstanceOf(TimeoutException.class);
        var pending = client.execute(type("getMe"));
        expect("getMe");
        client.shutdown();
        expect("close");
        assertThat(pending).isCompletedExceptionally();
        assertUnavailable();
    }

    @Test
    void incompatibleLibraryNeverReceivesCredentials() throws Exception {
        start(false, "2s", null);
        var version = expect("getOption");
        state("WaitTdlibParameters");
        reply(version, type("optionValueString").put("value", "1.7.0"));
        expect("close");
        assertUnavailable();
    }

    @Test
    void revokedSessionDoesNotStartAnotherLogin() throws Exception {
        initialize(true, "2s", label -> "mock".toCharArray());
        ready();
        state("WaitPhoneNumber");
        expect("close");
        assertUnavailable();
    }

    @Test
    void limitsPendingAndQueuedWork() throws Exception {
        initialize(false, "5s", null);
        ready();
        for (int i = 0; i < 32; i++) client.execute(type("getMe"));
        for (int i = 0; i < 32; i++) expect("getMe");
        for (int i = 0; i < 32; i++) client.execute(type("getMe"));
        assertThatThrownBy(() -> client.execute(type("getMe")).join())
                .hasCauseInstanceOf(RejectedExecutionException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Too Many Requests: retry after 45", "FLOOD_WAIT_45"})
    void floodWaitStopsFurtherSessionRequests(String message) throws Exception {
        initialize(false, "3s", null);
        ready();
        var first = client.execute(type("searchPublicChats"));
        reply(
                expect("searchPublicChats"),
                type("error")
                        .put("code", message.startsWith("FLOOD") ? 420 : 429)
                        .put("message", message));
        assertThatThrownBy(first::join)
                .cause()
                .isInstanceOfSatisfying(
                        TelegramApiException.class,
                        error -> {
                            assertThat(error.getStatusCode()).isEqualTo(429);
                            assertThat(error.getRetryAfter()).isEqualTo(45);
                        });
        assertThatThrownBy(() -> client.execute(type("getChat")).join())
                .hasCauseInstanceOf(TelegramApiException.class);
        assertThat(sent).isEmpty();
    }

    @Test
    void authorizationFailureWithdrawsReadiness() throws Exception {
        initialize(false, "3s", null);
        ready();
        var first = client.execute(type("searchPublicChats"));
        reply(expect("searchPublicChats"), type("error").put("code", 401));
        assertThatThrownBy(first::join).hasCauseInstanceOf(TelegramApiException.class);
        expect("close");
        assertUnavailable();
    }

    @Test
    @EnabledIfSystemProperty(named = "tdlib.smoke.library", matches = ".+")
    void nativeVersionAndGracefulCloseWithoutLogin() throws Exception {
        TdJson library = TdJson.load(System.getProperty("tdlib.smoke.library"));
        library.td_execute("{\"@type\":\"setLogVerbosityLevel\",\"new_verbosity_level\":0}");
        int id = library.td_create_client_id();
        library.td_send(id, "{\"@type\":\"getOption\",\"name\":\"version\"}");
        try {
            assertThat(receive(library, "optionValueString").path("value").asText())
                    .isEqualTo("1.8.72");
        } finally {
            library.td_send(id, "{\"@type\":\"close\"}");
            receive(library, "authorizationStateClosed");
        }
    }

    private JsonNode receive(TdJson library, String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (System.nanoTime() < deadline) {
            String json = library.td_receive(0.1);
            if (json == null) continue;
            var message = mapper.readTree(json);
            if (expected.equals(message.path("@type").asText())
                    || expected.equals(message.path("authorization_state").path("@type").asText()))
                return message;
        }
        throw new TimeoutException(expected);
    }
}

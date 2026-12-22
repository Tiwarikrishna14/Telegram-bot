package com.smartai.telegrambot.feature.calling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartai.telegrambot.feature.groupsearch.tdlib.TdLibClient;
import com.sun.jna.Pointer;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TelegramCallTest {
    private final TdLibClient client =
            mock(TdLibClient.class, withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
    private final TelegramCall call = new TelegramCall(client, 42);
    private final List<ObjectNode> sent = new ArrayList<>();
    private final ObjectNode info =
            type("userFullInfo").put("can_be_called", true).put("has_private_calls", false);

    private static ObjectNode type(String name) {
        return JsonNodeFactory.instance.objectNode().put("@type", name);
    }

    @BeforeEach
    void setup() {
        when(client.isReady()).thenReturn(true);
        when(client.execute(any()))
                .thenAnswer(
                        invocation -> {
                            ObjectNode query = invocation.getArgument(0);
                            sent.add(query);
                            JsonNode result =
                                    switch (query.path("@type").asText()) {
                                        case "searchPublicChat" ->
                                                type("chat")
                                                        .put("id", 42)
                                                        .set(
                                                                "type",
                                                                type("chatTypePrivate")
                                                                        .put("user_id", 42));
                                        case "getUser" -> {
                                            var user = type("user").put("id", 42);
                                            user.set("type", type("userTypeRegular"));
                                            user.putObject("usernames")
                                                    .putArray("active_usernames")
                                                    .add("Test_User");
                                            yield user;
                                        }
                                        case "getUserFullInfo" -> info;
                                        case "createCall" -> type("callId").put("id", 7);
                                        case "discardCall", "sendCallSignalingData" -> type("ok");
                                        default -> throw new AssertionError();
                                    };
                            return CompletableFuture.completedFuture(result);
                        });
    }

    @Test
    void resolutionRequiresPinnedAccountUsernameAndPrivacy() {
        call.resolve("test_user");
        assertThatThrownBy(() -> new TelegramCall(client, 43).resolve("Test_User"))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> call.resolve("someone_else"))
                .isInstanceOf(SecurityException.class);
        info.put("has_private_calls", true);
        assertThatThrownBy(() -> call.resolve("Test_User")).isInstanceOf(SecurityException.class);
        info.remove("can_be_called");
        info.put("has_private_calls", false);
        assertThatThrownBy(() -> call.resolve("Test_User")).isInstanceOf(SecurityException.class);
    }

    private ObjectNode consent(String challenge) {
        var message = type("message").put("chat_id", 42).put("is_outgoing", false);
        message.set("sender_id", type("messageSenderUser").put("user_id", 42));
        message.set(
                "content",
                type("messageText").set("text", type("formattedText").put("text", challenge)));
        return type("updateNewMessage").set("message", message);
    }

    private void dial() throws Exception {
        call.accept(consent(call.beginConsent()));
        call.awaitConsentFor(120_000);
        call.dial(type("callProtocol"));
    }

    @Test
    void freshDirectConsentAndOneAttemptOnly() throws Exception {
        var protocol = type("callProtocol");
        assertThatThrownBy(() -> call.dial(protocol)).isInstanceOf(SecurityException.class);
        var text = call.beginConsent();
        var forwarded = consent(text);
        ((ObjectNode) forwarded.path("message")).putObject("forward_info");
        call.accept(forwarded);
        var wrong = consent(text);
        ((ObjectNode) wrong.at("/message/sender_id")).put("user_id", 11);
        call.accept(wrong);
        call.accept(consent("old"));
        assertThatThrownBy(() -> call.awaitConsentFor(1))
                .isInstanceOf(java.util.concurrent.TimeoutException.class);
        assertThatThrownBy(() -> call.dial(protocol)).isInstanceOf(SecurityException.class);
        dial();
        assertThatThrownBy(() -> call.dial(protocol)).isInstanceOf(SecurityException.class);
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().path("is_video").asBoolean(true)).isFalse();
        assertThat(sent.getFirst().path("user_id").asLong()).isEqualTo(42);
    }

    private void update(int id, ObjectNode state) {
        var data = type("call").put("id", id).put("user_id", 42).put("is_outgoing", true);
        data.set("state", state);
        call.accept(type("updateCall").set("call", data));
    }

    @ParameterizedTest
    @CsvSource({
        "Declined,DECLINED",
        "Missed,UNANSWERED",
        "Disconnected,DISCONNECTED",
        "HungUp,HUNG_UP",
        "Empty,DISCARDED"
    })
    void remoteOutcome(String reason, TelegramCall.Outcome expected) throws Exception {
        dial();
        update(8, type("callStateError"));
        update(7, type("callStatePending").put("is_received", true));
        update(7, type("callStateDiscarded").set("reason", type("callDiscardReason" + reason)));
        assertThat(call.monitor(mock(CallMedia.class), System.nanoTime() + 1_000_000_000L))
                .isEqualTo(expected);
        call.stop();
        assertThat(sent).hasSize(1);
    }

    @Test
    void answerForwardsSignalingWithoutAssumingAudio() throws Exception {
        dial();
        var media = mock(CallMedia.class);
        when(media.nextSignal()).thenReturn(new byte[] {1}, (byte[]) null);
        update(7, type("callStateExchangingKeys"));
        var ready = type("callStateReady");
        update(7, ready);
        update(7, ready);
        call.accept(
                type("updateNewCallSignalingData").put("call_id", 7).put("data", new byte[] {2}));
        update(7, type("callStateError"));
        assertThat(call.monitor(media, System.nanoTime() + 1_000_000_000L))
                .isEqualTo(TelegramCall.Outcome.ERROR);
        verify(media).connect(ready);
        verify(media).receive(new byte[] {2});
        assertThat(sent.getLast().path("@type").asText()).isEqualTo("sendCallSignalingData");
    }

    @Test
    void localTimeoutDiscardsOnce() throws Exception {
        dial();
        assertThat(call.monitor(mock(CallMedia.class), System.nanoTime()))
                .isEqualTo(TelegramCall.Outcome.TIMEOUT);
        call.stop();
        call.stop();
        assertThat(sent).hasSize(2);
        assertThat(sent.getLast().path("@type").asText()).isEqualTo("discardCall");
        assertThat(sent.getLast().path("call_id").asInt()).isEqualTo(7);
    }

    @Test
    void serverRingTimeoutIsUnanswered() throws Exception {
        dial();
        update(7, type("callStateError").set("error", type("error").put("code", 4005000)));
        assertThat(call.monitor(mock(CallMedia.class), System.nanoTime() + 1_000_000_000L))
                .isEqualTo(TelegramCall.Outcome.UNANSWERED);
    }

    @Test
    void readyUsesCommonVersionAndHonorsRelayOnlyPolicy() throws Exception {
        var lib = mock(Ntg.class, withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        var handle = Pointer.createConstant(42);
        when(lib.ntg_instance_create()).thenReturn(handle);
        var versions = new com.sun.jna.StringArray(new String[] {"13.0.0"});
        when(lib.ntg_get_protocol(any()))
                .thenAnswer(
                        invocation -> {
                            Ntg.Protocol protocol = invocation.getArgument(0);
                            protocol.min = protocol.max = 92;
                            protocol.versions = versions;
                            protocol.count = 1;
                            return 0;
                        });
        var ready =
                type("callStateReady").put("allow_p2p", false).put("encryption_key", new byte[256]);
        var peer = ready.putObject("protocol").put("min_layer", 65).put("max_layer", 92);
        var offered = peer.putArray("library_versions").add("unsupported");
        var servers = ready.putArray("servers");
        servers.addObject()
                .put("id", "1")
                .put("port", 443)
                .put("ip_address", "192.0.2.1")
                .set("type", type("callServerTypeTelegramReflector").put("peer_tag", new byte[16]));
        servers.addObject()
                .put("id", "2")
                .put("port", 443)
                .put("ip_address", "192.0.2.2")
                .set("type", type("callServerTypeWebrtc").put("supports_turn", true));
        try (var media = new CallMedia(lib, 42, null)) {
            assertThatThrownBy(() -> media.connect(ready))
                    .isInstanceOf(IllegalStateException.class);
            offered.add("13.0.0");
            media.connect(ready);
            verify(lib)
                    .ntg_connect_p2p(
                            eq(handle),
                            eq(42L),
                            any(Pointer.class),
                            eq(2L),
                            eq(new String[] {"13.0.0"}),
                            eq(1L),
                            eq((byte) 0),
                            isNull());
        }
        verify(lib).ntg_stop(handle, 42);
        verify(lib).ntg_instance_destroy(handle);
    }

    @Test
    void nativeSetupFailureDestroysHandle() {
        var lib = mock(Ntg.class, withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        var handle = Pointer.createConstant(42);
        when(lib.ntg_instance_create()).thenReturn(handle);
        when(lib.ntg_create_p2p_call(handle, 42)).thenReturn(-1);
        assertThatThrownBy(() -> new CallMedia(lib, 42, null))
                .isInstanceOf(IllegalStateException.class);
        verify(lib).ntg_instance_destroy(handle);
    }

    @Test
    void privateSessionPersistsAndRejectsUnmarkedDirectory(@TempDir Path home) throws Exception {
        Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwx------"));
        for (String name : List.of("api-hash", "session.key"))
            Files.setPosixFilePermissions(
                    Files.createFile(home.resolve(name)),
                    PosixFilePermissions.fromString("rw-------"));
        Path session = CallOperator.session(home);
        assertThat(CallOperator.session(home)).isEqualTo(session);
        Files.delete(session.resolve(".calling-only"));
        assertThatIOException().isThrownBy(() -> CallOperator.session(home));
    }
}

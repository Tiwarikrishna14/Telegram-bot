package com.smartai.telegrambot.feature.calling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import java.io.*;
import java.lang.ref.Reference;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;

final class CallMedia implements AutoCloseable {
    private final Ntg lib;
    private final long user;
    private final Pointer handle;
    private final ArrayBlockingQueue<byte[]> outgoing = new ArrayBlockingQueue<>(128);
    private volatile boolean connected, failed, ended;
    private boolean created;
    private final Ntg.Signal signal =
            (instance, id, data, length, ctx) -> {
                if (length <= 0
                        || length > 65536
                        || !outgoing.offer(data.getByteArray(0, (int) length))) failed = true;
            };
    private final Ntg.Change change =
            (instance, id, info, ctx) -> {
                if (info.state == 1) connected = true;
                if (info.state >= 2) failed = true;
            };
    private final Ntg.End end =
            (instance, id, type, device, ctx) -> {
                if (type == 0 && device == 0) ended = true;
            };

    CallMedia(Ntg lib, long user, Path tone) {
        this.lib = lib;
        this.user = user;
        handle = Objects.requireNonNull(lib.ntg_instance_create());
        try {
            check(lib.ntg_on_signaling_data_callback(handle, signal, null));
            check(lib.ntg_on_connection_change_callback(handle, change, null));
            check(lib.ntg_on_stream_end_callback(handle, end, null));
            check(lib.ntg_create_p2p_call(handle, user));
            created = true;
            if (tone != null) source(0, 1, tone.toString());
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    private void source(int mode, int source, String file) {
        var audio = new Ntg.Audio();
        audio.source = source;
        audio.input = file;
        audio.write();
        var media = new Ntg.Media();
        media.microphone = audio.getPointer();
        check(lib.ntg_set_stream_sources(handle, user, mode, media));
        Reference.reachabilityFence(audio);
    }

    // Only the offline, synthetic peer installs a frame callback.
    void testReceiver(Ntg.Frames callback) {
        check(lib.ntg_on_frames_callback(handle, callback, null));
        source(1, 6, "");
    }

    static ObjectNode protocol(Ntg lib) {
        var p = new Ntg.Protocol();
        check(lib.ntg_get_protocol(p));
        try {
            if (p.min != 92 || p.max != 92 || p.count < 1 || p.count > 32)
                throw new IllegalStateException("Unsupported media protocol");
            var result =
                    JsonNodeFactory.instance
                            .objectNode()
                            .put("@type", "callProtocol")
                            .put("min_layer", p.min)
                            .put("max_layer", p.max)
                            .put("udp_p2p", p.p2p != 0)
                            .put("udp_reflector", p.reflector != 0);
            var versions = result.putArray("library_versions");
            for (String v : p.versions.getStringArray(0, (int) p.count)) versions.add(v);
            return result;
        } finally {
            lib.ntg_protocol_free(p);
        }
    }

    void connect(JsonNode state) throws IOException {
        var protocol = state.path("protocol");
        var ours = protocol(lib);
        var common = new ArrayList<String>();
        for (var version : protocol.path("library_versions"))
            for (var supported : ours.path("library_versions"))
                if (version.equals(supported)) common.add(version.asText());
        var endpoints = state.path("servers");
        if (common.isEmpty()
                || protocol.path("min_layer").asInt() > 92
                || protocol.path("max_layer").asInt() < 92
                || endpoints.isEmpty()
                || endpoints.size() > 128)
            throw new IllegalStateException("Incompatible peer protocol");
        var servers = (Ntg.Server[]) new Ntg.Server().toArray(endpoints.size());
        for (int i = 0; i < servers.length; i++) {
            var item = endpoints.get(i);
            var server = servers[i];
            server.id = item.path("id").asLong();
            server.ipv4 = item.path("ip_address").asText();
            server.ipv6 = item.path("ipv6_address").asText();
            server.port = (short) item.path("port").asInt();
            var type = item.path("type");
            switch (type.path("@type").asText()) {
                case "callServerTypeTelegramReflector" -> {
                    byte[] tag = type.path("peer_tag").binaryValue();
                    server.tag = new Memory(tag.length);
                    server.tag.write(0, tag, 0, tag.length);
                    server.size = tag.length;
                    server.tcp = flag(type.path("is_tcp").asBoolean());
                }
                case "callServerTypeWebrtc" -> {
                    server.username = type.path("username").asText();
                    server.password = type.path("password").asText();
                    server.turn = flag(type.path("supports_turn").asBoolean());
                    server.stun = flag(type.path("supports_stun").asBoolean());
                }
                default -> throw new IllegalArgumentException("Unknown call server");
            }
            server.write();
        }
        String custom = state.path("custom_parameters").asText("");
        byte[] key = state.path("encryption_key").binaryValue();
        try {
            connect(
                    key,
                    true,
                    servers,
                    common.toArray(String[]::new),
                    state.path("allow_p2p").asBoolean(),
                    custom.isBlank() ? null : custom);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    void connect(
            byte[] key,
            boolean caller,
            Ntg.Server[] servers,
            String[] versions,
            boolean allowP2p,
            String custom) {
        if (key.length != 256) throw new IllegalArgumentException("Invalid call key");
        check(lib.ntg_skip_exchange(handle, user, key, key.length, flag(caller)));
        check(
                lib.ntg_connect_p2p(
                        handle,
                        user,
                        servers.length == 0 ? null : servers[0].getPointer(),
                        servers.length,
                        versions,
                        versions.length,
                        flag(allowP2p),
                        custom));
        Reference.reachabilityFence(servers);
    }

    private static byte flag(boolean enabled) {
        return (byte) (enabled ? 1 : 0);
    }

    void receive(byte[] data) {
        check(lib.ntg_send_signaling_data(handle, user, data, data.length));
    }

    byte[] nextSignal() {
        return outgoing.poll();
    }

    boolean connected() {
        return connected;
    }

    boolean ended() {
        return ended;
    }

    boolean failed() {
        return failed;
    }

    private static void check(int code) {
        if (code != 0) throw new IllegalStateException("NTgCalls status " + code);
    }

    @Override
    public void close() {
        try {
            if (created) {
                int status = lib.ntg_stop(handle, user);
                if (status != -201) check(status);
            }
        } finally {
            lib.ntg_instance_destroy(handle);
            Reference.reachabilityFence(this);
        }
    }

    static void writeTone(Path file) throws IOException {
        try (var out = new BufferedOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < 48000 * 5; i++) {
                int second = i / 48000;
                int offset = i % 48000;
                double envelope =
                        Math.max(0, Math.min(1, Math.min(offset, 36000 - offset) / 960.0));
                int sample =
                        second == 0 || second == 4
                                ? 0
                                : (int)
                                        (8000
                                                * envelope
                                                * Math.sin(
                                                        2
                                                                * Math.PI
                                                                * (330 + 110 * second)
                                                                * offset
                                                                / 48000));
                out.write(sample);
                out.write(sample >>> 8);
            }
        }
    }
}

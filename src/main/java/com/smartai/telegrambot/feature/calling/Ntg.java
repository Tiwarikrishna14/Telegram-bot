package com.smartai.telegrambot.feature.calling;

import com.sun.jna.*;
import java.nio.file.Path;
import java.util.Map;

// Linux x86-64 C ABI from the NTgCalls 3.0.7 shared-library release. C bool is one byte.
interface Ntg extends Library {
    static Ntg load(Path path) {
        if (!path.isAbsolute()
                || Native.SIZE_T_SIZE != 8
                || !Platform.isLinux()
                || !Platform.isIntel())
            throw new IllegalArgumentException("Linux x86-64 and absolute NTgCalls path required");
        // WebRTC registers thread-local destructors that can outlive JNA's library handle.
        final int rtldNow = 2, rtldNodelete = 0x1000;
        var lib =
                Native.load(
                        path.toString(),
                        Ntg.class,
                        Map.of(OPTION_OPEN_FLAGS, rtldNow | rtldNodelete));
        if (!"3.0.7".equals(lib.ntg_get_version()))
            throw new IllegalStateException("Unexpected NTgCalls version");
        return lib;
    }

    @Structure.FieldOrder({"min", "max", "p2p", "reflector", "versions", "count"})
    class Protocol extends Structure {
        public int min, max;
        public byte p2p, reflector;
        public Pointer versions;
        public long count;
    }

    @Structure.FieldOrder({
        "id",
        "ipv4",
        "ipv6",
        "port",
        "username",
        "password",
        "turn",
        "stun",
        "tcp",
        "tag",
        "size"
    })
    class Server extends Structure {
        public long id;
        public String ipv4, ipv6;
        public short port;
        public String username = "", password = "";
        public byte turn, stun, tcp;
        public Pointer tag;
        public long size;
    }

    @Structure.FieldOrder({"source", "rate", "channels", "input", "keepOpen"})
    class Audio extends Structure {
        public int source, rate = 48000;
        public byte channels = 1;
        public String input;
        public byte keepOpen;
    }

    @Structure.FieldOrder({"microphone", "speaker", "camera", "screen"})
    class Media extends Structure implements Structure.ByValue {
        public Pointer microphone, speaker, camera, screen;
    }

    @Structure.FieldOrder({"state", "kind"})
    class Connection extends Structure implements Structure.ByValue {
        public int state, kind;
    }

    interface Signal extends Callback {
        void invoke(Pointer instance, long user, Pointer data, long size, Pointer context);
    }

    interface Change extends Callback {
        void invoke(Pointer instance, long user, Connection info, Pointer context);
    }

    interface End extends Callback {
        void invoke(Pointer instance, long user, int type, int device, Pointer context);
    }

    interface Frames extends Callback {
        void invoke(
                Pointer instance,
                long user,
                int mode,
                int device,
                Pointer frames,
                long count,
                Pointer context);
    }

    String ntg_get_version();

    Pointer ntg_instance_create();

    void ntg_instance_destroy(Pointer instance);

    int ntg_get_protocol(Protocol protocol);

    void ntg_protocol_free(Protocol protocol);

    int ntg_create_p2p_call(Pointer instance, long user);

    int ntg_set_stream_sources(Pointer instance, long user, int mode, Media media);

    int ntg_skip_exchange(Pointer instance, long user, byte[] key, long length, byte outgoing);

    int ntg_connect_p2p(
            Pointer instance,
            long user,
            Pointer servers,
            long count,
            String[] versions,
            long versionCount,
            byte allowP2p,
            String custom);

    int ntg_send_signaling_data(Pointer instance, long user, byte[] data, long length);

    int ntg_on_signaling_data_callback(Pointer instance, Signal signal, Pointer context);

    int ntg_on_connection_change_callback(Pointer instance, Change change, Pointer context);

    int ntg_on_stream_end_callback(Pointer instance, End end, Pointer context);

    int ntg_on_frames_callback(Pointer instance, Frames frames, Pointer context);

    int ntg_stop(Pointer instance, long user);
}

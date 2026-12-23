package com.smartai.telegrambot.feature.calling;

import java.lang.ref.Reference;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

final class MediaSmoke {
    static void run(Ntg lib, Path tone) throws Exception {
        var protocol = CallMedia.protocol(lib);
        System.out.println("NTgCalls " + lib.ntg_get_version() + " " + protocol);
        var loudFrames = new AtomicInteger();
        Ntg.Frames count =
                (handle, id, mode, device, frames, n, ctx) -> {
                    if (n == 0 || mode != 1 || device != 0) return;
                    // First ntg_frame on Linux x86-64. Count non-silent synthetic audio without
                    // retaining it.
                    var data = frames.getPointer(8);
                    long bytes = frames.getLong(16);
                    for (long i = 0; i + 1 < bytes && i < 8192; i += 2) {
                        if (Math.abs(data.getShort(i)) > 500) {
                            loudFrames.incrementAndGet();
                            break;
                        }
                    }
                };
        byte[] key = new SecureRandom().generateSeed(256);
        try (var source = new CallMedia(lib, 1, tone);
                var sink = new CallMedia(lib, 2, null)) {
            sink.testReceiver(count);
            var versions = new String[] {"13.0.0"};
            sink.connect(key, false, new Ntg.Server[0], versions, true, null);
            source.connect(key, true, new Ntg.Server[0], versions, true, null);
            long deadline = System.nanoTime() + 15_000_000_000L;
            while (System.nanoTime() < deadline && !source.failed() && !sink.failed()) {
                byte[] data;
                while ((data = source.nextSignal()) != null) sink.receive(data);
                while ((data = sink.nextSignal()) != null) source.receive(data);
                if (source.connected()
                        && sink.connected()
                        && loudFrames.get() > 20
                        && source.ended()) {
                    System.out.println("PASS local synthetic audio received and source ended");
                    return;
                }
                Thread.sleep(10);
            }
            System.err.printf(
                    "FAIL local media connected=%b/%b ended=%b frames=%d%n",
                    source.connected(), sink.connected(), source.ended(), loudFrames.get());
            throw new IllegalStateException("Local audio failed");
        } finally {
            Arrays.fill(key, (byte) 0);
            Reference.reachabilityFence(count);
        }
    }

    static void run(Ntg lib) throws Exception {
        Path tone = Files.createTempFile("call-tone-", ".pcm");
        try {
            CallMedia.writeTone(tone);
            run(lib, tone);
        } finally {
            Files.deleteIfExists(tone);
        }
    }
}

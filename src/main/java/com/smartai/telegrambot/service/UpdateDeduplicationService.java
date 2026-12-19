package com.smartai.telegrambot.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Service;

/** In-memory only: IDs are forgotten after capacity is exceeded and do not survive restarts. */
@Service
public class UpdateDeduplicationService {
    private static final int MAX = 10_000;
    private final Map<Long, Boolean> seen =
            java.util.Collections.synchronizedMap(
                    new LinkedHashMap<>(MAX, .75f, true) {
                        protected boolean removeEldestEntry(Map.Entry<Long, Boolean> e) {
                            return size() > MAX;
                        }
                    });

    public boolean firstTime(Long id) {
        if (id == null) return true;
        synchronized (seen) {
            return seen.putIfAbsent(id, Boolean.TRUE) == null;
        }
    }
}

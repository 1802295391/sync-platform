package com.sync.api.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class ImageTempStore {

    private static final long TTL_MS = 15 * 60 * 1000L; // 15 minutes

    private record TempEntry(byte[] data, long storedAtMs) {}

    private final Map<String, TempEntry> store = new ConcurrentHashMap<>();

    /** key = "runId:stepIdx:side"  (side = "before" or "after") */
    private static String key(String runId, int stepIdx, String side) {
        return runId + ":" + stepIdx + ":" + side;
    }

    /**
     * Stores original screenshot bytes decoded from the base64 PNG string
     * returned by ScreenshotService.getBase64Png().
     */
    public void store(String runId, int stepIdx, String side, String base64Png) {
        if (base64Png == null || base64Png.isEmpty()) return;
        try {
            byte[] bytes = Base64.getDecoder().decode(base64Png);
            store.put(key(runId, stepIdx, side), new TempEntry(bytes, System.currentTimeMillis()));
        } catch (Exception e) {
            log.warn("[ImageTempStore] Failed to store runId={} step={} side={}: {}",
                     runId, stepIdx, side, e.getMessage());
        }
    }

    /**
     * Returns the raw PNG bytes for the requested screenshot, or empty if
     * the entry has expired or was never stored.
     */
    public Optional<byte[]> get(String runId, int stepIdx, String side) {
        TempEntry entry = store.get(key(runId, stepIdx, side));
        if (entry == null) return Optional.empty();
        if (System.currentTimeMillis() - entry.storedAtMs() > TTL_MS) {
            store.remove(key(runId, stepIdx, side));
            return Optional.empty();
        }
        return Optional.of(entry.data());
    }

    /** Removes all entries older than TTL_MS. Runs every 60 seconds. */
    @Scheduled(fixedDelay = 60_000)
    public void evict() {
        long cutoff = System.currentTimeMillis() - TTL_MS;
        int[] removed = {0};
        store.entrySet().removeIf(e -> {
            if (e.getValue().storedAtMs() < cutoff) { removed[0]++; return true; }
            return false;
        });
        if (removed[0] > 0) {
            log.info("[ImageTempStore] Evicted {} expired entries", removed[0]);
        }
    }
}

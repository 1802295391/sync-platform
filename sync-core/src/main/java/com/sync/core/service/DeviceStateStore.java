package com.sync.core.service;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * In-memory replacement for Redis. Stores device heartbeat status,
 * stream URLs, and session slave device sets.
 */
@Component
public class DeviceStateStore {

    private final Map<String, Long>   statusTtl   = new ConcurrentHashMap<>(); // udid -> expireEpochMs
    private final Map<String, String> streamUrls  = new ConcurrentHashMap<>(); // udid -> wsUrl
    private final Map<Long, Set<Long>> sessionSlaves = new ConcurrentHashMap<>(); // sessionId -> deviceIds

    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "state-store-reaper");
        t.setDaemon(true);
        return t;
    });

    public DeviceStateStore() {
        reaper.scheduleAtFixedRate(this::reapExpired, 30, 30, TimeUnit.SECONDS);
    }

    // ── heartbeat ────────────────────────────────────────────────────

    public void setStatus(String udid, long ttlSeconds) {
        statusTtl.put(udid, System.currentTimeMillis() + ttlSeconds * 1000);
    }

    public void removeStatus(String udid) {
        statusTtl.remove(udid);
    }

    public boolean isOnline(String udid) {
        Long expire = statusTtl.get(udid);
        return expire != null && System.currentTimeMillis() < expire;
    }

    // ── stream URL ───────────────────────────────────────────────────

    public void setStreamUrl(String udid, String url) {
        streamUrls.put(udid, url);
    }

    public String getStreamUrl(String udid) {
        return streamUrls.get(udid);
    }

    // ── session slaves ───────────────────────────────────────────────

    public void addSlave(Long sessionId, Long deviceId) {
        sessionSlaves.computeIfAbsent(sessionId, k -> ConcurrentHashMap.newKeySet()).add(deviceId);
    }

    public void removeSession(Long sessionId) {
        sessionSlaves.remove(sessionId);
    }

    // ── cleanup ──────────────────────────────────────────────────────

    private void reapExpired() {
        long now = System.currentTimeMillis();
        statusTtl.entrySet().removeIf(e -> now >= e.getValue());
    }
}

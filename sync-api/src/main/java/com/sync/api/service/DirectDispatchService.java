package com.sync.api.service;

import com.sync.common.protocol.ActionMessage;
import com.sync.core.entity.Device;
import com.sync.core.entity.SyncSession;
import com.sync.core.service.DeviceService;
import com.sync.core.service.SessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dispatches sync actions to all devices in a session via ADB,
 * bypassing Sonic Agent entirely.
 *
 * Uses a session-level device info cache to avoid repeated DB lookups
 * on every single touch event (TOUCH_DOWN/MOVE/UP at 60 fps).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DirectDispatchService {

    private final SessionService     sessionService;
    private final DeviceService      deviceService;
    private final AdbCommandExecutor adbCommandExecutor;

    /**
     * Lightweight device info needed for touch dispatch.
     * Cached per session since udid/resolution don't change.
     */
    private record CachedDevice(long id, String udid, int w, int h) {}

    /**
     * sessionId → list of (id, udid, w, h) for all devices in the session.
     * Lazily populated on first dispatch; cleared when session closes.
     */
    private final Map<Long, List<CachedDevice>> deviceCache = new ConcurrentHashMap<>();

    /**
     * sessionId → master device id. Lazily populated.
     */
    private final Map<Long, Long> masterCache = new ConcurrentHashMap<>();

    public void dispatch(Long sessionId, ActionMessage action) {
        // ── Resolve device list from cache (or DB on first hit) ──────────
        List<CachedDevice> devices = deviceCache.get(sessionId);
        Long masterId = masterCache.get(sessionId);

        if (devices == null || masterId == null) {
            SyncSession session = sessionService.findById(sessionId).orElse(null);
            if (session == null) {
                log.warn("Session {} not found, dropping action", sessionId);
                return;
            }
            masterId = session.getMasterDeviceId();
            masterCache.put(sessionId, masterId);

            List<Long> deviceIds = new ArrayList<>(sessionService.getSlaveDeviceIds(sessionId));
            deviceIds.add(masterId);

            List<CachedDevice> list = new ArrayList<>(deviceIds.size());
            for (Long did : deviceIds) {
                deviceService.findById(did).ifPresent(d ->
                    list.add(new CachedDevice(d.getId(), d.getUdid(), d.getResolutionW(), d.getResolutionH()))
                );
            }
            devices = list;
            deviceCache.put(sessionId, devices);
        }

        // ── Dispatch ─────────────────────────────────────────────────────
        for (CachedDevice cd : devices) {
            if (action.isMasterOnly() && cd.id() != masterId) continue;
            if (action.isSlaveOnly() && cd.id() == masterId) continue;
            boolean ok = adbCommandExecutor.execute(cd.udid(), action, cd.w(), cd.h());
            if (!ok) {
                log.warn("adb command failed for device {}", cd.udid());
            }
        }
    }

    /** Call when a session is closed to free cache memory. */
    public void evictSession(Long sessionId) {
        deviceCache.remove(sessionId);
        masterCache.remove(sessionId);
    }
}

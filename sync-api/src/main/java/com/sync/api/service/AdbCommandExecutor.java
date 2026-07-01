package com.sync.api.service;

import com.sync.common.protocol.ActionMessage;
import com.sync.common.protocol.ActionType;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes touch and key commands on Android devices via adb.
 *
 * TOUCH_DOWN/MOVE/UP prefer a persistent `adb shell` process (one per device)
 * with `sendevent /dev/input/eventX` commands piped to stdin. This avoids
 * the ~50 ms adb connection overhead per event and delivers real-time,
 * continuous touch that follows the user's pointer accurately.
 *
 * On devices where sendevent is permission-denied (e.g. Android 16 without root),
 * the session falls back to short-lived `adb shell input tap/swipe` calls:
 *   DOWN  → record start position
 *   MOVE  → track latest position
 *   UP    → run `input swipe` (or `input tap` if pointer barely moved)
 *
 * KEY_EVENT and INPUT_EVENT always use short-lived `adb shell input` calls.
 */
@Slf4j
@Component
public class AdbCommandExecutor {

    @Value("${adb.path:adb}")
    private String adbPath;

    // ── Touch device metadata ─────────────────────────────────────────────────

    /**
     * @param path    /dev/input/eventX path on the device
     * @param maxX    maximum raw X value (from getevent -p "max N")
     * @param maxY    maximum raw Y value
     * @param hasSlot device supports ABS_MT_SLOT (Type B multi-touch protocol)
     */
    private record TouchDeviceInfo(String path, int maxX, int maxY, boolean hasSlot) {}

    private static final Pattern MAX_PATTERN = Pattern.compile("\\bmax (\\d+)");

    // ── Per-device persistent shell ───────────────────────────────────────────

    private static class TouchSession {
        final Process        shell;
        final OutputStream   stdin;
        final TouchDeviceInfo device;
        /** true = sendevent works; false = use adb input tap/swipe fallback */
        final boolean        sendeventOk;
        private int trackingId = 0;

        /**
         * Set true on DOWN, false before writing UP.
         * MOVE events that arrive after UP (due to queuing) are dropped when false.
         */
        volatile boolean pressing = false;

        // Counters for log throttling
        int moveReceived = 0;
        int moveSent     = 0;

        // Fallback state: accumulated gesture start position
        double fallbackStartX = 0, fallbackStartY = 0;
        double fallbackLastX  = 0, fallbackLastY  = 0;

        TouchSession(Process shell, TouchDeviceInfo device, boolean sendeventOk) {
            this.shell        = shell;
            this.stdin        = shell.getOutputStream();
            this.device       = device;
            this.sendeventOk  = sendeventOk;
        }

        boolean isAlive() { return shell.isAlive(); }

        /** Cycle tracking IDs 1–127 to disambiguate multi-touch slots. */
        int nextTrackingId() {
            trackingId = trackingId % 127 + 1;
            return trackingId;
        }
    }

    private final ConcurrentHashMap<String, TouchSession> sessions = new ConcurrentHashMap<>();

    // ── Public API ────────────────────────────────────────────────────────────

    public boolean execute(String udid, ActionMessage action, int screenW, int screenH) {
        try {
            return switch (action.getType()) {
                case TOUCH_DOWN  -> touchDown(udid, action.getX(), action.getY(), screenW, screenH);
                case TOUCH_MOVE  -> touchMove(udid, action.getX(), action.getY(), screenW, screenH);
                case TOUCH_UP    -> touchUp(udid, action.getDuration(), screenW, screenH);
                case SWIPE -> {
                    int sx1 = (int) (action.getX()  * screenW);
                    int sy1 = (int) (action.getY()  * screenH);
                    int sx2 = (int) (action.getX2() * screenW);
                    int sy2 = (int) (action.getY2() * screenH);
                    int dur = action.getDuration() > 0 ? action.getDuration() : 300;
                    log.info("[SWIPE] udid={} ({},{})→({},{}) dur={}ms", udid, sx1, sy1, sx2, sy2, dur);
                    yield runAdb(udid, "shell", "input", "swipe",
                            String.valueOf(sx1), String.valueOf(sy1),
                            String.valueOf(sx2), String.valueOf(sy2),
                            String.valueOf(dur));
                }
                case KEY_EVENT   -> runAdb(udid, "shell", "input", "keyevent",
                                        String.valueOf(action.getKeyCode()));
                case INPUT_EVENT -> {
                    String escaped = action.getText() != null
                            ? action.getText().replace(" ", "%s") : "";
                    yield runAdb(udid, "shell", "input", "text", escaped);
                }
                default -> {
                    log.warn("Unsupported action type: {}", action.getType());
                    yield false;
                }
            };
        } catch (Exception e) {
            log.error("adb execute failed for {}: {}", udid, e.getMessage());
            return false;
        }
    }

    /**
     * Fires a single tap on the device at normalized coordinates (0~1).
     * Uses {@code adb shell input swipe} to the same point for reliability.
     */
    public boolean tap(String udid, double relX, double relY, int screenW, int screenH) {
        int px = (int) (relX * screenW);
        int py = (int) (relY * screenH);
        log.info("[TAP] udid={} px=({},{}) rel=({},{})", udid, px, py, relX, relY);
        try {
            return runAdb(udid, "shell", "input", "swipe",
                    String.valueOf(px), String.valueOf(py),
                    String.valueOf(px), String.valueOf(py), "100");
        } catch (Exception e) {
            log.error("tap failed for {}: {}", udid, e.getMessage());
            return false;
        }
    }

    /**
     * Fires a long press on the device at normalized coordinates (0~1).
     * Sends TOUCH_DOWN, sleeps for the hold duration, then sends TOUCH_UP — the
     * same real-time path ConsoleView uses — so Android's long-press detector
     * measures actual wall-clock time and fires correctly.
     */
    public boolean longPress(String udid, double relX, double relY,
                            int screenW, int screenH, int duration) {
        int dur = duration > 0 ? duration : 800;
        log.info("[LONG_PRESS] udid={} rel=({},{}) dur={}ms", udid, relX, relY, dur);
        try {
            ActionMessage down = new ActionMessage();
            down.setType(ActionType.TOUCH_DOWN);
            down.setX(relX); down.setY(relY);
            execute(udid, down, screenW, screenH);

            Thread.sleep(dur);

            ActionMessage up = new ActionMessage();
            up.setType(ActionType.TOUCH_UP);
            up.setX(relX); up.setY(relY);
            execute(udid, up, screenW, screenH);
            return true;
        } catch (Exception e) {
            log.error("longPress failed for {}: {}", udid, e.getMessage());
            return false;
        }
    }

    @PreDestroy
    public void cleanup() {
        sessions.values().forEach(s -> s.shell.destroyForcibly());
        sessions.clear();
        log.info("Destroyed all touch sessions");
    }

    // ── Touch operations ──────────────────────────────────────────────────────

    /**
     * Sends MT DOWN (sendevent) or records start position (fallback).
     */
    private boolean touchDown(String udid, double relX, double relY,
                              int screenW, int screenH) throws Exception {
        TouchSession s = getSession(udid);
        s.pressing = true;

        if (!s.sendeventOk) {
            s.fallbackStartX = relX * screenW;
            s.fallbackStartY = relY * screenH;
            s.fallbackLastX  = s.fallbackStartX;
            s.fallbackLastY  = s.fallbackStartY;
            log.info("[TOUCH] DOWN  udid={} fallback px=({},{})",
                    udid, (int) s.fallbackStartX, (int) s.fallbackStartY);
            return true;
        }

        TouchDeviceInfo d = s.device;
        int tx  = clamp((int) (relX * d.maxX()), 0, d.maxX());
        int ty  = clamp((int) (relY * d.maxY()), 0, d.maxY());
        int tid = s.nextTrackingId();
        log.info("[TOUCH] DOWN  udid={} sendevent raw=({},{}) tid={}", udid, tx, ty, tid);

        StringBuilder sb = new StringBuilder();
        if (d.hasSlot()) se(sb, d.path(), 3, 47, 0);   // ABS_MT_SLOT = 0
        se(sb, d.path(), 3, 57, tid);                    // ABS_MT_TRACKING_ID
        se(sb, d.path(), 3, 53, tx);                     // ABS_MT_POSITION_X
        se(sb, d.path(), 3, 54, ty);                     // ABS_MT_POSITION_Y
        se(sb, d.path(), 1, 330, 1);                     // BTN_TOUCH = down
        se(sb, d.path(), 0, 0, 0);                       // SYN_REPORT
        write(s, sb);
        return true;
    }

    /**
     * Sends MT MOVE (sendevent) or tracks latest position (fallback).
     * Skips if no active session exists.
     */
    private boolean touchMove(String udid, double relX, double relY,
                              int screenW, int screenH) throws Exception {
        TouchSession s = sessions.get(udid);
        if (s == null || !s.isAlive()) return true;
        s.moveReceived++;
        if (!s.pressing) {
            log.info("[TOUCH] MOVE  udid={} DROPPED (pressing=false) total_recv={}", udid, s.moveReceived);
            return true;
        }

        if (!s.sendeventOk) {
            s.fallbackLastX = relX * screenW;
            s.fallbackLastY = relY * screenH;
            s.moveSent++;
            return true;
        }

        TouchDeviceInfo d = s.device;
        int tx = clamp((int) (relX * d.maxX()), 0, d.maxX());
        int ty = clamp((int) (relY * d.maxY()), 0, d.maxY());
        s.moveSent++;
        // Log every 10th sent MOVE to show throughput without flooding
        if (s.moveSent % 10 == 1) {
            log.info("[TOUCH] MOVE  udid={} sent={} raw=({},{})", udid, s.moveSent, tx, ty);
        }

        StringBuilder sb = new StringBuilder();
        if (d.hasSlot()) se(sb, d.path(), 3, 47, 0);   // ABS_MT_SLOT = 0
        se(sb, d.path(), 3, 53, tx);                     // ABS_MT_POSITION_X
        se(sb, d.path(), 3, 54, ty);                     // ABS_MT_POSITION_Y
        se(sb, d.path(), 0, 0, 0);                       // SYN_REPORT
        write(s, sb);
        return true;
    }

    /**
     * Sends MT UP (sendevent) or fires input tap/swipe (fallback).
     * Skips if no active session exists.
     */
    private boolean touchUp(String udid, int hintDuration, int screenW, int screenH) throws Exception {
        TouchSession s = sessions.get(udid);
        if (s == null || !s.isAlive()) return true;
        s.pressing = false; // clear before writing UP so queued MOVEs are dropped
        int recv = s.moveReceived; int sent = s.moveSent;
        s.moveReceived = 0;  s.moveSent = 0;

        if (!s.sendeventOk) {
            int x1 = (int) s.fallbackStartX;
            int y1 = (int) s.fallbackStartY;
            int x2 = (int) s.fallbackLastX;
            int y2 = (int) s.fallbackLastY;
            double dist = Math.hypot(x2 - x1, y2 - y1);
            if (dist < 10) {
                // Use hintDuration when provided (e.g. long press); otherwise default 100ms tap.
                int dur = hintDuration > 0 ? hintDuration : 100;
                log.info("[TOUCH] UP    udid={} fallback TAP  px=({},{}) dur={}ms move_recv={}", udid, x1, y1, dur, recv);
                return runAdb(udid, "shell", "input", "swipe",
                        String.valueOf(x1), String.valueOf(y1),
                        String.valueOf(x1), String.valueOf(y1), String.valueOf(dur));
            } else {
                int dur = hintDuration > 50 ? hintDuration : 200;
                log.info("[TOUCH] UP    udid={} fallback SWIPE ({},{})→({},{}) dist={} dur={}ms move_recv={}",
                        udid, x1, y1, x2, y2, (int) dist, dur, recv);
                return runAdb(udid, "shell", "input", "swipe",
                        String.valueOf(x1), String.valueOf(y1),
                        String.valueOf(x2), String.valueOf(y2), String.valueOf(dur));
            }
        }

        log.info("[TOUCH] UP    udid={} sendevent move_sent={} move_recv={}", udid, sent, recv);
        TouchDeviceInfo d = s.device;
        StringBuilder sb = new StringBuilder();
        if (d.hasSlot()) se(sb, d.path(), 3, 47, 0);   // ABS_MT_SLOT = 0
        se(sb, d.path(), 3, 57, -1);                     // ABS_MT_TRACKING_ID = -1 (release)
        se(sb, d.path(), 1, 330, 0);                     // BTN_TOUCH = up
        se(sb, d.path(), 0, 0, 0);                       // SYN_REPORT
        write(s, sb);
        return true;
    }

    // ── Session management ────────────────────────────────────────────────────

    private synchronized TouchSession getSession(String udid) throws Exception {
        TouchSession existing = sessions.get(udid);
        if (existing != null && existing.isAlive()) return existing;

        TouchDeviceInfo info = detectTouchDevice(udid);
        boolean canSendevent = probeSendeventPermission(udid, info.path());
        Process shell = new ProcessBuilder(adbPath, "-s", udid, "shell")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        TouchSession session = new TouchSession(shell, info, canSendevent);
        sessions.put(udid, session);
        log.info("Opened touch session: udid={} device={} maxX={} maxY={} hasSlot={} sendevent={}",
                udid, info.path(), info.maxX(), info.maxY(), info.hasSlot(),
                canSendevent ? "ok" : "denied(fallback)");
        return session;
    }

    /**
     * Probes whether sendevent is permitted on this device by running a no-op
     * SYN_REPORT (type=0 code=0 value=0). Returns false if permission is denied.
     */
    private boolean probeSendeventPermission(String udid, String devPath) {
        try {
            Process p = new ProcessBuilder(
                    adbPath, "-s", udid, "shell",
                    "sendevent", devPath, "0", "0", "0")
                    .redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes()).trim();
            int exit = p.waitFor();
            return exit == 0 && !out.contains("Permission denied");
        } catch (Exception e) {
            return false;
        }
    }

    private void write(TouchSession session, StringBuilder commands) throws IOException {
        byte[] bytes = commands.toString().getBytes();
        synchronized (session) {
            session.stdin.write(bytes);
            session.stdin.flush();
        }
    }

    // ── Touch device detection ────────────────────────────────────────────────

    /**
     * Runs `adb -s {udid} shell getevent -p` and finds the first input device
     * that exposes ABS_MT_POSITION_X (code 0035) and ABS_MT_POSITION_Y (code 0036).
     */
    private TouchDeviceInfo detectTouchDevice(String udid) throws Exception {
        Process proc = new ProcessBuilder(adbPath, "-s", udid, "shell", "getevent", "-p")
                .redirectErrorStream(true).start();
        String output = new String(proc.getInputStream().readAllBytes());
        proc.waitFor();

        String currentPath = null;
        boolean hasX = false, hasY = false, hasSlot = false;
        int maxX = 0, maxY = 0;

        for (String raw : output.split("\n")) {
            String line = raw.trim();

            if (line.startsWith("add device")) {
                if (hasX && hasY && currentPath != null) {
                    return new TouchDeviceInfo(currentPath, maxX, maxY, hasSlot);
                }
                currentPath = parseDevicePath(line);
                hasX = hasY = hasSlot = false;
                maxX = maxY = 0;
                continue;
            }

            if (currentPath == null) continue;

            if (line.contains("002f")) {
                hasSlot = true;
            } else if (line.contains("0035") && line.contains("max")) {
                int v = parseMax(line);
                if (v > 0) { hasX = true; maxX = v; }
            } else if (line.contains("0036") && line.contains("max")) {
                int v = parseMax(line);
                if (v > 0) { hasY = true; maxY = v; }
            }
        }

        if (hasX && hasY && currentPath != null) {
            return new TouchDeviceInfo(currentPath, maxX, maxY, hasSlot);
        }
        throw new RuntimeException("No touch input device found for " + udid);
    }

    private String parseDevicePath(String addDeviceLine) {
        int colon = addDeviceLine.indexOf(':');
        return colon >= 0 ? addDeviceLine.substring(colon + 1).trim() : null;
    }

    private int parseMax(String line) {
        Matcher m = MAX_PATTERN.matcher(line);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Appends one `sendevent PATH TYPE CODE VALUE\n` line to sb. */
    private void se(StringBuilder sb, String path, int type, int code, int value) {
        sb.append("sendevent ").append(path)
          .append(' ').append(type)
          .append(' ').append(code)
          .append(' ').append(value)
          .append('\n');
    }

    private int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private boolean runAdb(String udid, String... args) throws Exception {
        String[] full = new String[3 + args.length];
        full[0] = adbPath; full[1] = "-s"; full[2] = udid;
        System.arraycopy(args, 0, full, 3, args.length);
        Process proc = new ProcessBuilder(full).start();
        int exit = proc.waitFor();
        if (exit != 0) log.warn("adb exited {} for {} cmd={}", exit, udid, String.join(" ", full));
        return exit == 0;
    }
}

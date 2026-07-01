package com.sync.api.ws;

import com.sync.core.entity.Device;
import com.sync.core.repository.DeviceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WebSocket handler that streams H.264 video from a device via scrcpy 2.7.
 *
 * Protocol: client connects to /ws/scrcpy/{udid}, receives raw H.264 binary frames.
 *
 * scrcpy 2.7 startup:
 *   1. Push scrcpy-server-v2.7.jar to /data/local/tmp/scrcpy-server.jar on device
 *   2. Run via: adb shell CLASSPATH=... app_process / com.genymobile.scrcpy.Server 2.7 tunnel_forward=true audio=false control=false
 *   3. Set up: adb forward tcp:{port} localabstract:scrcpy
 *   4. Connect socket, read H.264 data (first 65 bytes = device metadata, then H.264 NAL units)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScrcpyStreamHandler extends BinaryWebSocketHandler {

    private static final String SCRCPY_JAR = "scrcpy-server-v2.7.jar";
    private static final String DEVICE_JAR_PATH = "/data/local/tmp/scrcpy-server.jar";
    private static final String SCRCPY_VERSION = "2.7";
    private static final int ADB_FORWARD_PORT_BASE = 27200;

    private final DeviceRepository deviceRepository;

    @Value("${adb.path:adb}")
    private String adbPath;

    // udid -> active session info
    private final Map<String, SessionInfo> activeSessions = new ConcurrentHashMap<>();
    // Port counter (simple rotation through 27200-27299)
    private static int portCounter = 0;

    private synchronized int nextPort() {
        int port = ADB_FORWARD_PORT_BASE + (portCounter % 100);
        portCounter++;
        return port;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession wsSession) throws Exception {
        String udid = extractUdid(wsSession);
        if (udid == null) {
            log.warn("No udid in scrcpy WS path: {}", wsSession.getUri());
            wsSession.close(CloseStatus.BAD_DATA);
            return;
        }

        // Verify device exists in DB
        if (deviceRepository.findByUdid(udid).isEmpty()) {
            log.warn("Device {} not found in DB", udid);
            wsSession.close(CloseStatus.BAD_DATA);
            return;
        }

        ScrcpyConfig config = parseConfig(wsSession.getUri());
        log.info("Scrcpy WS connection for device {} config max_size={} max_fps={}",
            udid, config.maxSize, config.maxFps);
        startStreaming(udid, wsSession, config);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession wsSession, CloseStatus status) {
        String udid = extractUdid(wsSession);
        if (udid != null) {
            stopStreaming(udid);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession wsSession, Throwable exception) {
        String udid = extractUdid(wsSession);
        log.error("Scrcpy WS transport error for {}: {}", udid, exception.getMessage());
        if (udid != null) {
            stopStreaming(udid);
        }
    }

    private void startStreaming(String udid, WebSocketSession wsSession, ScrcpyConfig config) {
        // Stop any existing session for this device first
        stopStreaming(udid);

        int port = nextPort();

        Thread streamThread = new Thread(() -> {
            try {
                runScrcpy(udid, port, wsSession, config);
            } catch (Exception e) {
                log.error("Scrcpy stream error for {}: {}", udid, e.getMessage());
            } finally {
                cleanup(udid, port);
                try {
                    if (wsSession.isOpen()) wsSession.close();
                } catch (IOException ignored) {}
            }
        }, "scrcpy-stream-" + udid);
        streamThread.setDaemon(true);

        SessionInfo info = new SessionInfo(streamThread, port, udid);
        activeSessions.put(udid, info);
        streamThread.start();
    }

    private void runScrcpy(String udid, int port, WebSocketSession wsSession, ScrcpyConfig config) throws Exception {
        // Step 1: Push scrcpy JAR to device
        if (Thread.currentThread().isInterrupted()) return;
        pushJar(udid);

        // Step 2: Start scrcpy on device
        String sizeArg = config.maxSize > 0 ? "max_size=" + config.maxSize + " " : "";
        String fpsArg = "max_fps=" + config.maxFps;
        String scrcpyCmd = String.format(
            "CLASSPATH=%s app_process / com.genymobile.scrcpy.Server %s " +
            "tunnel_forward=true audio=false control=false %s%s",
            DEVICE_JAR_PATH, SCRCPY_VERSION, sizeArg, fpsArg
        );
        Process scrcpyProc = new ProcessBuilder(adbPath, "-s", udid, "shell", scrcpyCmd)
            .redirectErrorStream(true)
            .start();

        // Log scrcpy stdout/stderr in background
        Thread drainThread = new Thread(() -> {
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(scrcpyProc.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    log.info("[scrcpy-device:{}] {}", udid, line);
                }
            } catch (IOException ignored) {}
        }, "scrcpy-drain-" + udid);
        drainThread.setDaemon(true);
        drainThread.start();

        // Update session with process reference
        SessionInfo info = activeSessions.get(udid);
        if (info != null) info.process = scrcpyProc;

        // Step 3: Wait for scrcpy to start (it prints "Device:" when ready)
        Thread.sleep(1500);

        // Step 4: Set up ADB port forward
        Process fwdProc = new ProcessBuilder(adbPath, "-s", udid, "forward",
            "tcp:" + port, "localabstract:scrcpy")
            .start();
        fwdProc.waitFor();

        // Step 5: Connect to scrcpy socket and stream data
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(0); // blocking reads; EOFException signals close
            log.info("Connected to scrcpy socket for device {} on port {}", udid, port);

            // Update session with socket reference
            if (info != null) info.socket = socket;

            java.io.DataInputStream socketIn = new java.io.DataInputStream(
                new java.io.BufferedInputStream(socket.getInputStream(), 131072));

            // scrcpy 2.7 preamble layout (confirmed via byte probe):
            //   64 bytes — device name (null-padded UTF-8)
            //    1 byte  — extra byte (padding / tunnel-mode flag)
            //    4 bytes — codec id  (e.g. 0x68323634 = "h264")
            //    4 bytes — encoded width  (big-endian int, scaled by max_size)
            //    4 bytes — encoded height (big-endian int, scaled by max_size)
            //  = 77 bytes total before the first packet header
            byte[] deviceName = new byte[64];
            socketIn.readFully(deviceName);
            socketIn.readFully(new byte[1]);            // skip extra byte
            int codecId     = socketIn.readInt();
            int encodedW    = socketIn.readInt();
            int encodedH    = socketIn.readInt();
            log.info("Scrcpy handshake: device='{}' codec=0x{} encoded={}x{}",
                new String(deviceName, java.nio.charset.StandardCharsets.UTF_8).trim(),
                Integer.toHexString(codecId), encodedW, encodedH);

            String sizeMsg = String.format(
                "{\"msg\":\"size\",\"width\":\"%d\",\"height\":\"%d\"}", encodedW, encodedH);
            wsSession.sendMessage(new org.springframework.web.socket.TextMessage(sizeMsg));

            // scrcpy 2.x packet framing:
            //   8 bytes — PTS in µs; Long.MIN_VALUE (0x8000...) = codec-config packet
            //   4 bytes — payload size
            //   N bytes — H.264 Annex B payload (one complete access unit)
            int totalPackets = 0;
            byte[] packetBuf = new byte[0];

            while (wsSession.isOpen() && !Thread.currentThread().isInterrupted()) {
                long pts  = socketIn.readLong();
                int  size = socketIn.readInt();
                if (size < 0 || size > 4 * 1024 * 1024) {
                    log.warn("Scrcpy packet size {} out of range (pts=0x{}), stopping",
                        size, Long.toHexString(pts));
                    break;
                }
                if (packetBuf.length < size) packetBuf = new byte[size];
                socketIn.readFully(packetBuf, 0, size);
                wsSession.sendMessage(new BinaryMessage(ByteBuffer.wrap(packetBuf, 0, size)));
                totalPackets++;
            }
            log.info("Scrcpy stream ended for {}, {} packets sent", udid, totalPackets);
        }
    }

    private void stopStreaming(String udid) {
        SessionInfo info = activeSessions.remove(udid);
        if (info == null) return;

        // Close socket
        if (info.socket != null) {
            try { info.socket.close(); } catch (IOException ignored) {}
        }

        // Kill scrcpy process
        if (info.process != null) {
            info.process.destroy();
        }

        // Kill scrcpy on device
        try {
            new ProcessBuilder(adbPath, "-s", udid, "shell", "pkill -f scrcpy").start().waitFor();
        } catch (Exception ignored) {}

        // Remove port forward
        try {
            new ProcessBuilder(adbPath, "-s", udid, "forward", "--remove", "tcp:" + info.port)
                .start().waitFor();
        } catch (Exception ignored) {}

        // Interrupt stream thread
        info.thread.interrupt();
        log.info("Stopped scrcpy stream for device {}", udid);
    }

    private void cleanup(String udid, int port) {
        // Only remove the port-specific forward; do NOT pkill scrcpy here.
        // stopStreaming() already handles pkill, and running it again here would
        // race against a newly started scrcpy for the next session.
        try {
            new ProcessBuilder(adbPath, "-s", udid, "forward", "--remove", "tcp:" + port)
                .start().waitFor();
        } catch (Exception ignored) {}
    }

    private void pushJar(String udid) throws IOException, InterruptedException {
        // Extract JAR from classpath to temp file then push
        ClassPathResource resource = new ClassPathResource(SCRCPY_JAR);
        Path tempJar = Files.createTempFile("scrcpy-server", ".jar");
        try (InputStream is = resource.getInputStream()) {
            Files.copy(is, tempJar, StandardCopyOption.REPLACE_EXISTING);
        }

        Process pushProc = new ProcessBuilder(
            adbPath, "-s", udid, "push", tempJar.toString(), DEVICE_JAR_PATH
        ).start();
        int exitCode = pushProc.waitFor();
        Files.deleteIfExists(tempJar);

        if (exitCode != 0) {
            throw new IOException("Failed to push scrcpy JAR to device " + udid);
        }
        log.info("Pushed scrcpy JAR to device {}", udid);
    }

    private String extractUdid(WebSocketSession session) {
        if (session.getUri() == null) return null;
        String path = session.getUri().getPath();
        // Path: /ws/scrcpy/{udid}
        String[] parts = path.split("/");
        return parts.length >= 4 ? parts[3] : null;
    }

    private static class SessionInfo {
        final Thread thread;
        final int port;
        final String udid;
        volatile Process process;
        volatile Socket socket;

        SessionInfo(Thread thread, int port, String udid) {
            this.thread = thread;
            this.port = port;
            this.udid = udid;
        }
    }

    private static class ScrcpyConfig {
        final int maxSize;
        final int maxFps;

        ScrcpyConfig(int maxSize, int maxFps) {
            this.maxSize = maxSize;
            this.maxFps = maxFps;
        }
    }

    private static ScrcpyConfig parseConfig(URI uri) {
        int maxSize = 720;
        int maxFps = 15;
        String query = uri.getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                String[] kv = pair.split("=", 2);
                if (kv.length == 2) {
                    try {
                        switch (kv[0]) {
                            case "max_size": maxSize = Integer.parseInt(kv[1]); break;
                            case "max_fps":  maxFps  = Integer.parseInt(kv[1]); break;
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return new ScrcpyConfig(maxSize, maxFps);
    }
}

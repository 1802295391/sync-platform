package com.sync.api.service;

import com.sync.common.protocol.AgentMessage;
import com.sync.core.service.DeviceService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Scans locally connected adb devices and registers them in the database.
 * Runs once at startup and can be triggered via POST /api/devices/sync.
 *
 * This allows device registration without relying on Sonic Agent, which is
 * useful when devices are connected before or after the agent starts.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdbDeviceScanner {

    private static final String AGENT_KEY = "local-agent-001";

    private final DeviceService deviceService;

    @Value("${adb.path:adb}")
    private String adbPath;

    @PostConstruct
    public void scanOnStartup() {
        log.info("Scanning adb devices on startup...");
        scan();
    }

    /**
     * Runs `adb devices`, queries each online device for its properties,
     * and upserts them via DeviceService.syncDevice().
     *
     * @return number of devices registered/updated
     */
    public int scan() {
        List<String> udids = listAdbDevices();
        java.util.Set<String> present = new java.util.HashSet<>(udids);
        int count = 0;
        for (String udid : udids) {
            try {
                AgentMessage.DeviceInfo info = queryDeviceInfo(udid);
                deviceService.syncDevice(AGENT_KEY, info);
                count++;
            } catch (Exception e) {
                log.warn("Failed to sync adb device {}: {}", udid, e.getMessage());
            }
        }
        int offlined = deviceService.reconcileLocalDevices(AGENT_KEY, present);
        log.info("adb scan complete: {}/{} synced, {} offlined", count, udids.size(), offlined);
        return count;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void periodicScan() {
        scan();
    }

    // -------------------------------------------------------------------------
    // Internals
    // -------------------------------------------------------------------------

    /** Returns UDIDs of devices in 'device' state (excludes unauthorized/offline). */
    List<String> listAdbDevices() {
        List<String> udids = new ArrayList<>();
        try {
            Process proc = new ProcessBuilder(adbPath, "devices").start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                String line;
                boolean headerPassed = false;
                while ((line = reader.readLine()) != null) {
                    if (!headerPassed) { headerPassed = true; continue; } // skip "List of devices attached"
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    String[] parts = line.split("\\s+", 2);
                    if (parts.length == 2 && "device".equals(parts[1].trim())) {
                        udids.add(parts[0].trim());
                    }
                }
            }
            proc.waitFor();
        } catch (Exception e) {
            log.error("adb devices failed: {}", e.getMessage());
        }
        log.info("adb devices found: {}", udids);
        return udids;
    }

    /** Queries a single device's properties via adb shell getprop and wm size. */
    private AgentMessage.DeviceInfo queryDeviceInfo(String udid) throws Exception {
        AgentMessage.DeviceInfo info = new AgentMessage.DeviceInfo();
        info.setUdId(udid);
        info.setStatus("ONLINE");
        info.setPlatform(1); // Android

        info.setModel(adbGetprop(udid, "ro.product.model"));
        info.setManufacturer(adbGetprop(udid, "ro.product.brand"));
        info.setVersion(adbGetprop(udid, "ro.build.version.release"));

        // wm size returns "Physical size: WxH" or "Override size: WxH"
        String wmSize = adbShell(udid, "wm size");
        String resolution = parseWmSize(wmSize);
        info.setSize(resolution);

        log.info("adb device info: udid={} model={} brand={} version={} size={}",
            udid, info.getModel(), info.getManufacturer(), info.getVersion(), info.getSize());
        return info;
    }

    private String adbGetprop(String udid, String prop) throws Exception {
        return adbShell(udid, "getprop " + prop).trim();
    }

    private String adbShell(String udid, String cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(adbPath, "-s", udid, "shell", cmd);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append("\n");
        }
        proc.waitFor();
        return sb.toString().trim();
    }

    /**
     * Parses "Physical size: 720x1520" or "Override size: 720x1520" → "720x1520".
     * Falls back to the raw string if the expected format is not found.
     */
    private String parseWmSize(String wmOutput) {
        if (wmOutput == null || wmOutput.isBlank()) return "";
        // "Physical size: 720x1520" or "Override size: 720x1520"
        int colon = wmOutput.indexOf(':');
        if (colon >= 0 && colon < wmOutput.length() - 1) {
            return wmOutput.substring(colon + 1).trim();
        }
        return wmOutput.trim();
    }
}

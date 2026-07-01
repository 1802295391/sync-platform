package com.sync.core.service;

import com.sync.common.protocol.AgentMessage;
import com.sync.core.entity.Device;
import com.sync.core.repository.DeviceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceService {

    private final DeviceRepository deviceRepository;
    private final DeviceStateStore  stateStore;

    private static final long HEARTBEAT_TTL_SECONDS = 30L;

    /**
     * Upserts a single device from a Sonic Agent deviceDetail message.
     *
     * Sonic field mapping:
     *   info.udId          → device.udid
     *   info.manufacturer  → device.brand
     *   info.model         → device.model
     *   info.version       → device.androidVersion  (OS version; column keeps old name)
     *   info.size          → device.resolutionW / resolutionH  ("1080x2400")
     *   info.platform      → device.platform  (1=Android, 2=iOS)
     */
    @Transactional
    public void syncDevice(String agentKey, AgentMessage.DeviceInfo info) {
        String udid = info.getUdId();
        if (udid == null || udid.isBlank()) return;

        String sonicStatus = info.getStatus();
        boolean isOnline = "ONLINE".equalsIgnoreCase(sonicStatus);

        Optional<Device> existing = deviceRepository.findByUdid(udid);
        Device device = existing.orElseGet(Device::new);
        device.setUdid(udid);
        device.setAgentId(agentKey);

        // Always update hardware info when present, regardless of online/offline
        if (info.getModel() != null && !info.getModel().isBlank())               device.setModel(info.getModel());
        if (info.getManufacturer() != null && !info.getManufacturer().isBlank()) device.setBrand(info.getManufacturer());
        if (info.getVersion() != null && !info.getVersion().isBlank())           device.setAndroidVersion(info.getVersion());
        if (info.getSize() != null && !info.getSize().isBlank())                 parseAndSetResolution(device, info.getSize());
        if (info.getPlatform() != 0)                                             device.setPlatform(info.getPlatform());

        if (isOnline) {
            device.setStatus("online");
            device.setLastSeen(LocalDateTime.now());
            stateStore.setStatus(udid, HEARTBEAT_TTL_SECONDS);
        } else {
            device.setStatus("offline");
            stateStore.removeStatus(udid);
        }

        deviceRepository.save(device);
        log.info("Synced device udid={} sonicStatus={} localStatus={} from agent={}",
            udid, sonicStatus, device.getStatus(), agentKey);
    }

    @Transactional
    public void markAgentDevicesOffline(String agentKey) {
        List<Device> devices = deviceRepository.findByAgentId(agentKey);
        devices.forEach(d -> {
            d.setStatus("offline");
            deviceRepository.save(d);
            stateStore.removeStatus(d.getUdid());
        });
    }

    /**
     * 本地 adb 重扫对账:把 agentKey 下 status=online 但已不在 present 集合的设备标 offline。
     * @return 标为离线的台数
     */
    @Transactional
    public int reconcileLocalDevices(String agentKey, Set<String> present) {
        List<Device> devices = deviceRepository.findByAgentId(agentKey);
        int offlined = 0;
        for (Device d : devices) {
            if ("online".equals(d.getStatus()) && !present.contains(d.getUdid())) {
                d.setStatus("offline");
                deviceRepository.save(d);
                stateStore.removeStatus(d.getUdid());
                offlined++;
            }
        }
        return offlined;
    }

    /**
     * 心跳超时回收:把 status=online 且 lastSeen 早于 (now - threshold) 的设备标 offline。
     * lastSeen 为 null 视为未纳入追踪,跳过。
     * @return 标为离线的台数
     */
    @Transactional
    public int reapStaleDevices(Duration threshold) {
        LocalDateTime cutoff = LocalDateTime.now().minus(threshold);
        List<Device> online = deviceRepository.findByStatus("online");
        int offlined = 0;
        for (Device d : online) {
            if (d.getLastSeen() != null && d.getLastSeen().isBefore(cutoff)) {
                d.setStatus("offline");
                deviceRepository.save(d);
                stateStore.removeStatus(d.getUdid());
                offlined++;
            }
        }
        return offlined;
    }

    /** 全量设备(含离线),供设备管理视图使用。 */
    public List<Device> listAllDevices() {
        return deviceRepository.findAll();
    }

    public void saveStreamUrl(String udid, String agentHost, int streamPort) {
        String url = "ws://" + agentHost + ":" + streamPort;
        stateStore.setStreamUrl(udid, url);
        log.info("Stream URL saved for {}: {}", udid, url);
    }

    public String getStreamUrl(String udid) {
        return stateStore.getStreamUrl(udid);
    }

    public List<Device> listOnlineDevices() {
        return deviceRepository.findByStatus("online");
    }

    public Optional<Device> findById(Long id) {
        return deviceRepository.findById(id);
    }

    public Optional<Device> findByUdid(String udid) {
        return deviceRepository.findByUdid(udid);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** Parses "1080x2400" → resolutionW=1080, resolutionH=2400. Silently ignores malformed input. */
    private void parseAndSetResolution(Device device, String size) {
        if (size == null || !size.contains("x")) return;
        try {
            String[] parts = size.split("x", 2);
            device.setResolutionW(Integer.parseInt(parts[0].trim()));
            device.setResolutionH(Integer.parseInt(parts[1].trim()));
        } catch (NumberFormatException e) {
            log.warn("Cannot parse resolution '{}': {}", size, e.getMessage());
        }
    }

    public record StreamInfo(String wsUrl, int width, int height) {}

    public Optional<StreamInfo> getStreamInfo(Long deviceId) {
        return deviceRepository.findById(deviceId).map(device -> {
            // Direct scrcpy 2.7 stream via sync-api (bypasses Sonic Agent — incompatible with Android 16)
            // Use relative path so the frontend proxies through Vite (dev) or the same origin (prod)
            String url = "/ws/scrcpy/" + device.getUdid();
            return new StreamInfo(url, device.getResolutionW(), device.getResolutionH());
        });
    }
}

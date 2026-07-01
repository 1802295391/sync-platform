package com.sync.api.service;

import com.sync.core.service.DeviceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 心跳超时回收:周期把长时间未上报(lastSeen 超阈值)的 online 设备标为 offline,
 * 覆盖 agent 半开连接(WS 未触发 channelInactive 但已停止上报)的场景。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceHealthMonitor {

    static final Duration STALE_THRESHOLD = Duration.ofSeconds(180);

    private final DeviceService deviceService;

    @Scheduled(fixedDelay = 60_000)
    public void reapStaleDevices() {
        int offlined = deviceService.reapStaleDevices(STALE_THRESHOLD);
        if (offlined > 0) {
            log.info("device health reaper: {} stale device(s) marked offline", offlined);
        }
    }
}

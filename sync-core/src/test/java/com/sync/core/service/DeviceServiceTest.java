package com.sync.core.service;

import com.sync.common.protocol.AgentMessage;
import com.sync.core.entity.Device;
import com.sync.core.repository.DeviceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeviceServiceTest {

    @Mock DeviceRepository deviceRepository;
    @Mock StringRedisTemplate redisTemplate;
    @Mock ValueOperations<String, String> valueOps;
    @InjectMocks DeviceService deviceService;

    private AgentMessage.DeviceInfo sonicInfo() {
        AgentMessage.DeviceInfo info = new AgentMessage.DeviceInfo();
        info.setUdId("UDID_001");
        info.setModel("Pixel 6");
        info.setManufacturer("Google");
        info.setVersion("14");
        info.setSize("1080x2400");
        info.setPlatform(1);
        info.setStatus("ONLINE");
        return info;
    }

    @Test
    void shouldRegisterNewDevice() {
        when(deviceRepository.findByUdid("UDID_001")).thenReturn(Optional.empty());
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        deviceService.syncDevice("agent_01", sonicInfo());

        verify(deviceRepository).save(argThat(d ->
            d.getUdid().equals("UDID_001") &&
            d.getAgentId().equals("agent_01") &&
            d.getStatus().equals("online") &&
            d.getResolutionW() == 1080 &&
            d.getResolutionH() == 2400 &&
            d.getPlatform() == 1
        ));
    }

    @Test
    void shouldUpdateExistingDeviceStatus() {
        Device existing = new Device();
        existing.setUdid("UDID_001");
        existing.setStatus("offline");
        existing.setAgentId("agent_01");

        when(deviceRepository.findByUdid("UDID_001")).thenReturn(Optional.of(existing));
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        deviceService.syncDevice("agent_01", sonicInfo());

        verify(deviceRepository).save(argThat(d -> d.getStatus().equals("online")));
    }

    @Test
    void shouldReturnStreamInfo() {
        Device device = new Device();
        device.setId(1L);
        device.setUdid("UDID_001");
        device.setAgentId("agent_01");
        device.setResolutionW(1312);
        device.setResolutionH(2848);

        when(deviceRepository.findById(1L)).thenReturn(Optional.of(device));

        Optional<DeviceService.StreamInfo> info = deviceService.getStreamInfo(1L);

        assertTrue(info.isPresent());
        assertEquals("/ws/scrcpy/UDID_001", info.get().wsUrl());
        assertEquals(1312, info.get().width());
        assertEquals(2848, info.get().height());
    }

    private Device dev(String udid, String status) {
        Device d = new Device();
        d.setUdid(udid);
        d.setStatus(status);
        d.setAgentId("local-agent-001");
        return d;
    }

    @Test
    void syncDeviceSetsLastSeenWhenOnline() {
        when(deviceRepository.findByUdid("UDID_001")).thenReturn(Optional.empty());
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        deviceService.syncDevice("agent_01", sonicInfo());

        verify(deviceRepository).save(argThat(d -> d.getLastSeen() != null));
    }

    @Test
    void reconcileMarksMissingLocalDevicesOffline() {
        Device a = dev("A", "online");   // 仍在 adb 列表 → 保留
        Device b = dev("B", "online");   // 已从 adb 消失 → 标离线
        Device c = dev("C", "offline");  // 本来就离线 → 不动
        when(deviceRepository.findByAgentId("local-agent-001")).thenReturn(List.of(a, b, c));
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        int offlined = deviceService.reconcileLocalDevices("local-agent-001", Set.of("A"));

        assertEquals(1, offlined);
        assertEquals("offline", b.getStatus());
        assertEquals("online", a.getStatus());
        verify(deviceRepository).save(b);
        verify(deviceRepository, never()).save(a);
        verify(deviceRepository, never()).save(c);
    }

    @Test
    void reapMarksStaleOnlineDevicesOffline() {
        Device fresh = dev("F", "online");
        fresh.setLastSeen(LocalDateTime.now().minusSeconds(30));
        Device stale = dev("S", "online");
        stale.setLastSeen(LocalDateTime.now().minusSeconds(300));
        Device nullSeen = dev("N", "online");   // lastSeen == null → 跳过
        when(deviceRepository.findByStatus("online")).thenReturn(List.of(fresh, stale, nullSeen));
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        int offlined = deviceService.reapStaleDevices(Duration.ofSeconds(180));

        assertEquals(1, offlined);
        assertEquals("offline", stale.getStatus());
        assertEquals("online", fresh.getStatus());
        assertEquals("online", nullSeen.getStatus());
        verify(deviceRepository).save(stale);
        verify(deviceRepository, never()).save(fresh);
        verify(deviceRepository, never()).save(nullSeen);
    }

    @Test
    void listAllDevicesReturnsRepoFindAll() {
        Device a = dev("A", "online");
        Device b = dev("B", "offline");
        when(deviceRepository.findAll()).thenReturn(List.of(a, b));

        assertEquals(2, deviceService.listAllDevices().size());
    }
}

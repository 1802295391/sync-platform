package com.sync.api.service;

import com.sync.core.service.DeviceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DeviceHealthMonitorTest {

    @Mock DeviceService deviceService;
    @InjectMocks DeviceHealthMonitor monitor;

    @Test
    void reapDelegatesWith180sThreshold() {
        monitor.reapStaleDevices();
        verify(deviceService).reapStaleDevices(Duration.ofSeconds(180));
    }
}

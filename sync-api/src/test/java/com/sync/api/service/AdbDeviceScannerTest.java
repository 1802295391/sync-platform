package com.sync.api.service;

import com.sync.core.service.DeviceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdbDeviceScannerTest {

    @Mock DeviceService deviceService;

    @Test
    void scanReconcilesWithEmptyPresentSetWhenAdbReturnsNothing() {
        AdbDeviceScanner scanner = spy(new AdbDeviceScanner(deviceService));
        doReturn(List.of()).when(scanner).listAdbDevices();

        scanner.scan();

        // adb 无设备时,仍应以空集合对账(把原本 online 的本地设备标离线)
        verify(deviceService).reconcileLocalDevices("local-agent-001", Collections.emptySet());
        verify(deviceService, never()).syncDevice(any(), any());
    }
}

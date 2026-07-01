package com.sync.api.service;

import com.sync.common.protocol.ActionMessage;
import com.sync.common.protocol.ActionType;
import com.sync.core.entity.Device;
import com.sync.core.entity.SyncSession;
import com.sync.core.service.DeviceService;
import com.sync.core.service.SessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DirectDispatchServiceTest {

    @Mock SessionService sessionService;
    @Mock DeviceService deviceService;
    @Mock AdbCommandExecutor adbCommandExecutor;
    @InjectMocks DirectDispatchService service;

    @Test
    void dispatch_sendsToMasterAndAllSlaves() {
        SyncSession session = new SyncSession();
        session.setMasterDeviceId(1L);
        when(sessionService.findById(10L)).thenReturn(Optional.of(session));
        when(sessionService.getSlaveDeviceIds(10L)).thenReturn(List.of(2L, 3L));
        when(deviceService.findById(1L)).thenReturn(Optional.of(device(1L)));
        when(deviceService.findById(2L)).thenReturn(Optional.of(device(2L)));
        when(deviceService.findById(3L)).thenReturn(Optional.of(device(3L)));
        when(adbCommandExecutor.execute(any(), any(), anyInt(), anyInt())).thenReturn(true);

        ActionMessage action = new ActionMessage();
        action.setType(ActionType.TOUCH_DOWN);
        action.setX(0.5); action.setY(0.5);

        service.dispatch(10L, action);

        verify(adbCommandExecutor, times(3)).execute(anyString(), eq(action), anyInt(), anyInt());
    }

    @Test
    void dispatch_doesNothingWhenSessionNotFound() {
        when(sessionService.findById(99L)).thenReturn(Optional.empty());

        service.dispatch(99L, new ActionMessage());

        verifyNoInteractions(adbCommandExecutor);
    }

    private Device device(Long id) {
        Device d = new Device();
        d.setId(id);
        d.setAgentId("local-agent-001");
        d.setUdid("udid-" + id);
        d.setResolutionW(1080); d.setResolutionH(1920);
        d.setPlatform(1);
        return d;
    }
}

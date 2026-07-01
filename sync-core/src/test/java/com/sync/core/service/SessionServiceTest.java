package com.sync.core.service;

import com.sync.core.entity.Device;
import com.sync.core.entity.SessionSlave;
import com.sync.core.entity.SyncSession;
import com.sync.core.repository.DeviceRepository;
import com.sync.core.repository.SessionSlaveRepository;
import com.sync.core.repository.SyncSessionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SessionServiceTest {

    @Mock SyncSessionRepository sessionRepository;
    @Mock SessionSlaveRepository slaveRepository;
    @Mock DeviceRepository deviceRepository;
    @Mock StringRedisTemplate redisTemplate;
    @Mock SetOperations<String, String> setOps;
    @InjectMocks SessionService sessionService;

    @Test
    void shouldCreateSessionWithMasterAndSlaves() {
        Device master = new Device(); master.setId(1L); master.setUdid("MASTER");
        Device slave1 = new Device(); slave1.setId(2L); slave1.setUdid("SLAVE1");

        when(redisTemplate.opsForSet()).thenReturn(setOps);
        when(sessionRepository.save(any())).thenAnswer(inv -> {
            SyncSession s = inv.getArgument(0);
            s.setId(100L);
            return s;
        });

        SyncSession session = sessionService.createSession("测试会话", 1L, List.of(2L), "user_01");

        assertThat(session.getId()).isEqualTo(100L);
        assertThat(session.getMasterDeviceId()).isEqualTo(1L);
        assertThat(session.getStatus()).isEqualTo("active");
        verify(slaveRepository).save(any(SessionSlave.class));
    }

    @Test
    void addSlaves_savesNewEntitiesAndUpdatesRedis() {
        when(redisTemplate.opsForSet()).thenReturn(setOps);
        when(slaveRepository.existsById(any())).thenReturn(false);

        sessionService.addSlaves(1L, List.of(3L, 4L));

        verify(slaveRepository, times(2)).save(any(SessionSlave.class));
        verify(setOps).add("session:1:devices", "3", "4");
    }

    @Test
    void addSlaves_skipsAlreadyExistingSlaves() {
        when(slaveRepository.existsById(any())).thenReturn(true);

        sessionService.addSlaves(1L, List.of(3L));

        verify(slaveRepository, never()).save(any());
        verifyNoInteractions(redisTemplate);
    }
}

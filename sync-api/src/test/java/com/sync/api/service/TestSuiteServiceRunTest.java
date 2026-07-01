package com.sync.api.service;

import com.sync.core.entity.SuiteDeviceRun;
import com.sync.core.entity.SuiteRun;
import com.sync.core.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TestSuiteServiceRunTest {

    @Mock TestSuiteRepository       suiteRepo;
    @Mock TestSuiteScriptRepository suiteScriptRepo;
    @Mock SuiteRunRepository        suiteRunRepo;
    @Mock SuiteDeviceRunRepository  deviceRunRepo;
    @Mock ReplayRunRepository       runRepo;
    @Mock ReplayService             replayService;

    TestSuiteService service;

    @BeforeEach
    void setUp() {
        service = new TestSuiteService(suiteRepo, suiteScriptRepo, suiteRunRepo,
                deviceRunRepo, runRepo, replayService);
    }

    private SuiteDeviceRun deviceRun(String suiteRunId, String udid) {
        SuiteDeviceRun dr = new SuiteDeviceRun();
        dr.setSuiteRunId(suiteRunId);
        dr.setTargetUdid(udid);
        dr.setStatus("running");
        return dr;
    }

    @Test
    void replaySuiteForDevice_allPass_marksPassed() {
        SuiteDeviceRun dr = deviceRun("SR1", "udidA");
        when(deviceRunRepo.findBySuiteRunIdAndTargetUdid("SR1", "udidA")).thenReturn(Optional.of(dr));
        when(deviceRunRepo.findBySuiteRunId("SR1")).thenReturn(List.of(dr));
        when(suiteRunRepo.findBySuiteRunId("SR1")).thenReturn(Optional.empty()); // 收敛分支不展开
        when(replayService.executeScriptRun(anyLong(), eq("udidA"), anyString(), eq("SR1"), eq(1)))
                .thenReturn("done");

        service.replaySuiteForDevice("SR1", "udidA", List.of(10L, 11L, 12L));

        assertEquals("passed", dr.getStatus());
        assertEquals(3, dr.getPassedScripts());
        assertEquals(0, dr.getFailedScripts());
        verify(replayService, times(3))
                .executeScriptRun(anyLong(), eq("udidA"), anyString(), eq("SR1"), eq(1));
    }

    @Test
    void replaySuiteForDevice_failFast_stopsAtFailure() {
        SuiteDeviceRun dr = deviceRun("SR1", "udidA");
        when(deviceRunRepo.findBySuiteRunIdAndTargetUdid("SR1", "udidA")).thenReturn(Optional.of(dr));
        when(deviceRunRepo.findBySuiteRunId("SR1")).thenReturn(List.of(dr));
        when(suiteRunRepo.findBySuiteRunId("SR1")).thenReturn(Optional.empty());
        // 第 1 个脚本 done,第 2 个 error → 第 3 个不应被调用
        when(replayService.executeScriptRun(eq(10L), eq("udidA"), anyString(), eq("SR1"), eq(1)))
                .thenReturn("done");
        when(replayService.executeScriptRun(eq(11L), eq("udidA"), anyString(), eq("SR1"), eq(1)))
                .thenReturn("error");

        service.replaySuiteForDevice("SR1", "udidA", List.of(10L, 11L, 12L));

        assertEquals("failed", dr.getStatus());
        assertEquals(1, dr.getPassedScripts());
        assertEquals(1, dr.getFailedScripts());
        assertNotNull(dr.getFailReason());
        verify(replayService, never())
                .executeScriptRun(eq(12L), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void replaySuiteForDevice_stoppedResult_marksStopped() {
        SuiteDeviceRun dr = deviceRun("SR1", "udidA");
        when(deviceRunRepo.findBySuiteRunIdAndTargetUdid("SR1", "udidA")).thenReturn(Optional.of(dr));
        when(deviceRunRepo.findBySuiteRunId("SR1")).thenReturn(List.of(dr));
        when(suiteRunRepo.findBySuiteRunId("SR1")).thenReturn(Optional.empty());
        when(replayService.executeScriptRun(eq(10L), eq("udidA"), anyString(), eq("SR1"), eq(1)))
                .thenReturn("stopped");

        service.replaySuiteForDevice("SR1", "udidA", List.of(10L, 11L));

        assertEquals("stopped", dr.getStatus());
        verify(replayService, never())
                .executeScriptRun(eq(11L), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void maybeFinishSuiteRun_allTerminal_marksDone() {
        SuiteDeviceRun a = deviceRun("SR1", "udidA"); a.setStatus("passed");
        SuiteDeviceRun b = deviceRun("SR1", "udidB"); b.setStatus("passed");
        when(deviceRunRepo.findBySuiteRunIdAndTargetUdid("SR1", "udidB")).thenReturn(Optional.of(b));
        when(deviceRunRepo.findBySuiteRunId("SR1")).thenReturn(List.of(a, b));
        SuiteRun sr = new SuiteRun(); sr.setSuiteRunId("SR1"); sr.setStatus("running");
        when(suiteRunRepo.findBySuiteRunId("SR1")).thenReturn(Optional.of(sr));
        when(replayService.executeScriptRun(anyLong(), eq("udidB"), anyString(), eq("SR1"), eq(1)))
                .thenReturn("done");

        // udidB 跑完后触发收敛(udidA 已 passed)
        service.replaySuiteForDevice("SR1", "udidB", List.of(30L));

        ArgumentCaptor<SuiteRun> cap = ArgumentCaptor.forClass(SuiteRun.class);
        verify(suiteRunRepo).save(cap.capture());
        assertEquals("done", cap.getValue().getStatus());
        assertNotNull(cap.getValue().getFinishedAt());
    }

    @Test
    void stopSuiteRun_propagatesCancelToInflightChild() {
        SuiteDeviceRun dr = deviceRun("SR1", "udidA");
        when(deviceRunRepo.findBySuiteRunIdAndTargetUdid("SR1", "udidA")).thenReturn(Optional.of(dr));
        when(deviceRunRepo.findBySuiteRunId("SR1")).thenReturn(List.of(dr));
        lenient().when(suiteRunRepo.findBySuiteRunId("SR1")).thenReturn(Optional.empty());
        // executeScriptRun 内部触发停止,模拟在飞脚本被取消后返回 stopped
        when(replayService.executeScriptRun(eq(10L), eq("udidA"), anyString(), eq("SR1"), eq(1)))
                .thenAnswer(inv -> {
                    service.stopSuiteRun("SR1");
                    return "stopped";
                });

        service.replaySuiteForDevice("SR1", "udidA", List.of(10L, 11L));

        // 停止时把在飞子 runId 传给 replayService.cancelRun
        verify(replayService, atLeastOnce()).cancelRun(anyString());
        assertEquals("stopped", dr.getStatus());
        verify(replayService, never())
                .executeScriptRun(eq(11L), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void startBatch_scriptTarget_savesBatchWithNullSuiteId() {
        TestSuiteService selfMock = org.mockito.Mockito.mock(TestSuiteService.class);
        ReflectionTestUtils.setField(service, "self", selfMock);

        service.startBatch("下单脚本", null, List.of(99L), List.of("udidA", "udidB"), 7L);

        ArgumentCaptor<SuiteRun> cap = ArgumentCaptor.forClass(SuiteRun.class);
        verify(suiteRunRepo).save(cap.capture());
        SuiteRun sr = cap.getValue();
        assertNull(sr.getSuiteId());
        assertEquals("下单脚本", sr.getSuiteName());
        assertEquals(7L, sr.getScheduledTaskId());
        assertEquals(2, sr.getTotalDevices());
        assertEquals("running", sr.getStatus());
        verify(deviceRunRepo, times(2)).save(any());
        verify(selfMock).replaySuiteForDevice(anyString(), eq("udidA"), eq(List.of(99L)));
        verify(selfMock).replaySuiteForDevice(anyString(), eq("udidB"), eq(List.of(99L)));
    }

    @Test
    void recordNoDeviceBatch_savesFailedBatchWithZeroDevices() {
        String runId = service.recordNoDeviceBatch("夜间回归", 7L);

        ArgumentCaptor<SuiteRun> cap = ArgumentCaptor.forClass(SuiteRun.class);
        verify(suiteRunRepo).save(cap.capture());
        SuiteRun sr = cap.getValue();
        assertEquals("failed", sr.getStatus());
        assertEquals(0, sr.getTotalDevices());
        assertNull(sr.getSuiteId());
        assertEquals(7L, sr.getScheduledTaskId());
        assertNotNull(sr.getFinishedAt());
        assertEquals(runId, sr.getSuiteRunId());
        verify(deviceRunRepo, never()).save(any());
    }
}

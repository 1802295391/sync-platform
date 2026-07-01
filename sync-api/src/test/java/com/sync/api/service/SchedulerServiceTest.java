package com.sync.api.service;

import com.sync.core.entity.Device;
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ScheduledTask;
import com.sync.core.entity.TestSuite;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ScheduledTaskRepository;
import com.sync.core.repository.SuiteRunRepository;
import com.sync.core.service.DeviceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SchedulerServiceTest {

    @Mock ScheduledTaskRepository taskRepo;
    @Mock SuiteRunRepository      suiteRunRepo;
    @Mock DeviceService           deviceService;
    @Mock TestSuiteService        suiteService;
    @Mock ReplayScriptRepository  scriptRepo;

    SchedulerService scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new SchedulerService(taskRepo, suiteRunRepo, deviceService, suiteService, scriptRepo);
    }

    private ScheduledTask task(long id, String type, long targetId, String udids) {
        ScheduledTask t = new ScheduledTask();
        t.setId(id);
        t.setName("夜间回归");
        t.setTargetType(type);
        t.setTargetId(targetId);
        t.setCron("0 2 * * *");
        t.setTargetUdids(udids);
        t.setEnabled(true);
        return t;
    }

    private Device device(String udid) {
        Device d = new Device();
        d.setUdid(udid);
        d.setStatus("online");
        return d;
    }

    @Test
    void fireOne_skipsWhenPreviousStillRunning() {
        ScheduledTask t = task(1L, "suite", 5L, "udidA");
        when(suiteRunRepo.existsByScheduledTaskIdAndStatus(1L, "running")).thenReturn(true);

        scheduler.fireOne(t);

        verify(deviceService, never()).listOnlineDevices();
        verify(suiteService, never()).startBatch(any(), any(), any(), any(), any());
        verify(suiteService, never()).recordNoDeviceBatch(any(), any());
    }

    @Test
    void fireOne_allOffline_recordsFailedBatch() {
        ScheduledTask t = task(1L, "suite", 5L, "udidA,udidB");
        when(suiteRunRepo.existsByScheduledTaskIdAndStatus(1L, "running")).thenReturn(false);
        when(deviceService.listOnlineDevices()).thenReturn(List.of());

        scheduler.fireOne(t);

        verify(suiteService).recordNoDeviceBatch("夜间回归", 1L);
        verify(suiteService, never()).startBatch(any(), any(), any(), any(), any());
    }

    @Test
    void fireOne_suiteTarget_startsBatchWithOnlineSubset() {
        ScheduledTask t = task(1L, "suite", 5L, "udidA,udidB,udidC");
        when(suiteRunRepo.existsByScheduledTaskIdAndStatus(1L, "running")).thenReturn(false);
        when(deviceService.listOnlineDevices()).thenReturn(List.of(device("udidA"), device("udidC")));
        when(suiteService.scriptIdsOf(5L)).thenReturn(List.of(10L, 11L));
        TestSuite suite = new TestSuite();
        suite.setName("登录回归");
        when(suiteService.getSuite(5L)).thenReturn(suite);

        scheduler.fireOne(t);

        verify(suiteService).startBatch("登录回归", 5L, List.of(10L, 11L),
                List.of("udidA", "udidC"), 1L);
    }

    @Test
    void fireOne_scriptTarget_startsSingleScriptBatch() {
        ScheduledTask t = task(1L, "script", 99L, "udidA");
        when(suiteRunRepo.existsByScheduledTaskIdAndStatus(1L, "running")).thenReturn(false);
        when(deviceService.listOnlineDevices()).thenReturn(List.of(device("udidA")));
        ReplayScript sc = new ReplayScript();
        sc.setName("下单脚本");
        when(scriptRepo.findById(99L)).thenReturn(Optional.of(sc));

        scheduler.fireOne(t);

        verify(suiteService).startBatch(eq("下单脚本"), isNull(), eq(List.of(99L)),
                eq(List.of("udidA")), eq(1L));
    }

    @Test
    void fireOne_scriptTargetMissing_skipsWithoutBatch() {
        ScheduledTask t = task(1L, "script", 99L, "udidA");
        when(suiteRunRepo.existsByScheduledTaskIdAndStatus(1L, "running")).thenReturn(false);
        when(deviceService.listOnlineDevices()).thenReturn(List.of(device("udidA")));
        when(scriptRepo.findById(99L)).thenReturn(Optional.empty());

        scheduler.fireOne(t);

        verify(suiteService, never()).startBatch(any(), any(), any(), any(), any());
        verify(suiteService, never()).recordNoDeviceBatch(any(), any());
    }

    @Test
    void tick_firesDueTaskAndRecomputesNextFire() {
        SchedulerService spy = spy(scheduler);
        doNothing().when(spy).fireOne(any());
        ScheduledTask due = task(1L, "suite", 5L, "udidA");
        due.setNextFireAt(LocalDateTime.now().minusMinutes(1));
        when(taskRepo.findByEnabledTrue()).thenReturn(List.of(due));

        spy.tick();

        verify(spy).fireOne(due);
        assertNotNull(due.getLastFireAt());
        assertTrue(due.getNextFireAt().isAfter(LocalDateTime.now()));
        verify(taskRepo).save(due);
    }

    @Test
    void tick_skipsNotYetDue() {
        SchedulerService spy = spy(scheduler);
        ScheduledTask future = task(1L, "suite", 5L, "udidA");
        future.setNextFireAt(LocalDateTime.now().plusHours(1));
        when(taskRepo.findByEnabledTrue()).thenReturn(List.of(future));

        spy.tick();

        verify(spy, never()).fireOne(any());
        verify(taskRepo, never()).save(any());
    }

    @Test
    void tick_badCron_doesNotBreakOtherTasks() {
        SchedulerService spy = spy(scheduler);
        doNothing().when(spy).fireOne(any());
        ScheduledTask bad = task(1L, "suite", 5L, "udidA");
        bad.setCron("garbage");
        bad.setNextFireAt(LocalDateTime.now().minusMinutes(1));
        ScheduledTask good = task(2L, "suite", 6L, "udidB");
        good.setNextFireAt(LocalDateTime.now().minusMinutes(1));
        when(taskRepo.findByEnabledTrue()).thenReturn(List.of(bad, good));

        spy.tick();

        verify(spy).fireOne(good);
    }
}

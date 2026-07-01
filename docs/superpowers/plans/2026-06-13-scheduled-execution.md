# 定时执行(Scheduled Execution)Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 给 sync-platform 加"到点自动起一个回放批次"的定时调度,支持测试集/单脚本两种目标、标准 cron 触发、离线设备过滤、重叠跳过、启用停用开关,结果落入现有 `/suite-runs` 批次历史。

**Architecture:** 单个 DB 轮询器(`@Scheduled(fixedDelay=30s)` 的 `SchedulerService.tick()`)扫 `scheduled_task` 表里启用且到点(`now ≥ next_fire_at`)的任务,调 `fireOne()` 触发一个批次,再用 cron 重算 `next_fire_at`。单脚本与测试集统一走泛化后的 `TestSuiteService.startBatch(...)`,产出 `SuiteRun`,复用现有并行回放/批次历史机制。状态全在 DB,重启自动恢复。

**Tech Stack:** Spring Boot 3.2.5 / Java 17 / JPA / Spring `CronExpression`(6 字段,5 字段自动补秒)/ JUnit5 + Mockito / Vue3 + Element Plus + TypeScript。

**约定:**
- 仓库根 `/Users/mt/sync-platform`,git 分支 `sync-platform`。
- Maven 用全路径 `/opt/homebrew/bin/mvn`(PATH 上没有)。
- 后端测试命令统一:`/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=<类名>`(`-am` 连带构建被依赖的 sync-common/core/gateway)。
- 单元测试纯 Mockito,不连真实 DB/Redis。
- 每个 Task 末尾 commit。最后的"重启 sync-api"步骤**必须先问用户**再执行。

---

## File Structure

**新建(后端)**
- `sync-core/src/main/java/com/sync/core/entity/ScheduledTask.java` — 定时任务实体。
- `sync-core/src/main/java/com/sync/core/repository/ScheduledTaskRepository.java` — 仓库。
- `sync-api/src/main/java/com/sync/api/service/CronSupport.java` — cron 规范化/校验/算下次触发的静态工具。
- `sync-api/src/main/java/com/sync/api/service/SchedulerService.java` — 轮询器 + fireOne。
- `sync-api/src/main/java/com/sync/api/controller/ScheduledTaskController.java` — REST 接口。
- 测试:`CronSupportTest`、`SchedulerServiceTest`(均在 `sync-api/src/test/java/com/sync/api/service/`)。

**修改(后端)**
- `sync-core/.../entity/SuiteRun.java` — `suiteId` 改可空,新增 `scheduledTaskId` 字段。
- `sync-core/.../repository/SuiteRunRepository.java` — 加 `existsByScheduledTaskIdAndStatus`。
- `sync-api/.../service/TestSuiteService.java` — 加 `startBatch`、`recordNoDeviceBatch`,`runSuite` 改薄封装。
- `sync-api/src/main/resources/schema.sql` — 新增 `scheduled_task` 表 + `suite_runs` 迁移列 + 改 `suite_id` 可空。

**新建/修改(前端)**
- `sync-frontend/src/types/index.ts` — 加 `ScheduledTask` 类型。
- `sync-frontend/src/api/scheduled.ts` — 新建 API 封装。
- `sync-frontend/src/views/ScheduledTasksView.vue` — 新建视图。
- `sync-frontend/src/router/index.ts` — 加路由。
- `sync-frontend/src/App.vue` — 加侧栏入口。

---

## Task 1: 数据模型 —— SuiteRun 改造 + scheduled_task 表 + ScheduledTask 实体

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/entity/SuiteRun.java`
- Create: `sync-core/src/main/java/com/sync/core/entity/ScheduledTask.java`
- Modify: `sync-api/src/main/resources/schema.sql`

- [ ] **Step 1: SuiteRun.suiteId 改可空 + 加 scheduledTaskId**

把 `SuiteRun.java` 的 `suiteId` 列改为可空,并新增 `scheduledTaskId`。替换这两段:

原:
```java
    @Column(name = "suite_id", nullable = false)
    private Long suiteId;
```
改为:
```java
    @Column(name = "suite_id")
    private Long suiteId;

    /** 来源定时任务 id;手动触发的批次为 null */
    @Column(name = "scheduled_task_id")
    private Long scheduledTaskId;
```

- [ ] **Step 2: 新建 ScheduledTask 实体**

创建 `sync-core/src/main/java/com/sync/core/entity/ScheduledTask.java`:
```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "scheduled_task")
public class ScheduledTask {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String name;

    /** suite | script */
    @Column(name = "target_type", nullable = false, length = 16)
    private String targetType;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Column(nullable = false, length = 64)
    private String cron;

    /** 逗号分隔的固定 udid 列表 */
    @Column(name = "target_udids", nullable = false, columnDefinition = "TEXT")
    private String targetUdids;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "next_fire_at")
    private LocalDateTime nextFireAt;

    @Column(name = "last_fire_at")
    private LocalDateTime lastFireAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
```

- [ ] **Step 3: schema.sql 加表 + 迁移**

在 `sync-api/src/main/resources/schema.sql` 末尾追加:
```sql
-- 定时任务
CREATE TABLE IF NOT EXISTS scheduled_task (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    name          VARCHAR(128) NOT NULL,
    target_type   VARCHAR(16)  NOT NULL COMMENT 'suite|script',
    target_id     BIGINT       NOT NULL,
    cron          VARCHAR(64)  NOT NULL,
    target_udids  TEXT         NOT NULL COMMENT '逗号分隔 udid 列表',
    enabled       TINYINT(1)   NOT NULL DEFAULT 1,
    next_fire_at  DATETIME     NULL,
    last_fire_at  DATETIME     NULL,
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Migration: suite_runs 关联定时任务 + suite_id 允许为空(单脚本批次)
ALTER TABLE suite_runs
  ADD COLUMN IF NOT EXISTS scheduled_task_id BIGINT NULL COMMENT '来源定时任务 id';
ALTER TABLE suite_runs MODIFY COLUMN suite_id BIGINT NULL;
```

- [ ] **Step 4: 编译 sync-core 验证**

Run: `/opt/homebrew/bin/mvn -pl sync-core -am compile`
Expected: BUILD SUCCESS。

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-core/src/main/java/com/sync/core/entity/SuiteRun.java \
        sync-core/src/main/java/com/sync/core/entity/ScheduledTask.java \
        sync-api/src/main/resources/schema.sql
git commit -m "feat(scheduler): ScheduledTask 实体 + SuiteRun 关联定时任务/可空 suiteId + schema"
```

---

## Task 2: 仓库 —— ScheduledTaskRepository + SuiteRunRepository 扩展

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/repository/ScheduledTaskRepository.java`
- Modify: `sync-core/src/main/java/com/sync/core/repository/SuiteRunRepository.java`

- [ ] **Step 1: 新建 ScheduledTaskRepository**

创建 `sync-core/src/main/java/com/sync/core/repository/ScheduledTaskRepository.java`:
```java
package com.sync.core.repository;

import com.sync.core.entity.ScheduledTask;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ScheduledTaskRepository extends JpaRepository<ScheduledTask, Long> {
    List<ScheduledTask> findByEnabledTrue();
    List<ScheduledTask> findAllByOrderByIdDesc();
}
```

- [ ] **Step 2: SuiteRunRepository 加 exists 方法**

在 `SuiteRunRepository.java` 接口体内加一行(放在 `findAllByOrderByStartedAtDesc()` 下面):
```java
    boolean existsByScheduledTaskIdAndStatus(Long scheduledTaskId, String status);
```

- [ ] **Step 3: 编译验证**

Run: `/opt/homebrew/bin/mvn -pl sync-core -am compile`
Expected: BUILD SUCCESS。

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-core/src/main/java/com/sync/core/repository/ScheduledTaskRepository.java \
        sync-core/src/main/java/com/sync/core/repository/SuiteRunRepository.java
git commit -m "feat(scheduler): ScheduledTaskRepository + SuiteRun 在跑判断查询"
```

---

## Task 3: CronSupport 工具(TDD)

5 字段标准 cron(`0 2 * * *`)自动补秒成 Spring 的 6 字段(`0 0 2 * * *`);6 字段原样使用。

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/CronSupport.java`
- Test: `sync-api/src/test/java/com/sync/api/service/CronSupportTest.java`

- [ ] **Step 1: 写失败测试**

创建 `sync-api/src/test/java/com/sync/api/service/CronSupportTest.java`:
```java
package com.sync.api.service;

import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

class CronSupportTest {

    @Test
    void normalize_fiveFields_prependsSeconds() {
        assertEquals("0 0 2 * * *", CronSupport.normalize("0 2 * * *"));
    }

    @Test
    void normalize_sixFields_unchanged() {
        assertEquals("0 0 2 * * *", CronSupport.normalize("0 0 2 * * *"));
    }

    @Test
    void normalize_collapsesExtraSpaces() {
        assertEquals("0 30 9 * * 1", CronSupport.normalize("30   9 * * 1"));
    }

    @Test
    void isValid_acceptsFiveAndSixFields() {
        assertTrue(CronSupport.isValid("0 2 * * *"));
        assertTrue(CronSupport.isValid("0 0 2 * * *"));
    }

    @Test
    void isValid_rejectsGarbageAndNull() {
        assertFalse(CronSupport.isValid("not a cron"));
        assertFalse(CronSupport.isValid(null));
        assertFalse(CronSupport.isValid(""));
    }

    @Test
    void next_dailyAt2_returnsSameDay0200() {
        LocalDateTime base = LocalDateTime.of(2026, 6, 13, 1, 0, 0);
        assertEquals(LocalDateTime.of(2026, 6, 13, 2, 0, 0),
                CronSupport.next("0 2 * * *", base));
    }

    @Test
    void next_dailyAt2_afterTime_rollsToNextDay() {
        LocalDateTime base = LocalDateTime.of(2026, 6, 13, 3, 0, 0);
        assertEquals(LocalDateTime.of(2026, 6, 14, 2, 0, 0),
                CronSupport.next("0 2 * * *", base));
    }
}
```

- [ ] **Step 2: 运行测试验证失败**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=CronSupportTest`
Expected: 编译失败(`CronSupport` 不存在)。

- [ ] **Step 3: 实现 CronSupport**

创建 `sync-api/src/main/java/com/sync/api/service/CronSupport.java`:
```java
package com.sync.api.service;

import org.springframework.scheduling.support.CronExpression;
import java.time.LocalDateTime;

/** cron 规范化/校验/算下次触发。5 字段标准 cron 自动补秒成 Spring 6 字段。 */
public final class CronSupport {

    private CronSupport() {}

    /** "0 2 * * *"(5 段)→ "0 0 2 * * *"(6 段);6 段原样。多余空白折叠成单空格。 */
    public static String normalize(String cron) {
        String trimmed = cron.trim().replaceAll("\\s+", " ");
        int fields = trimmed.isEmpty() ? 0 : trimmed.split(" ").length;
        return fields == 5 ? "0 " + trimmed : trimmed;
    }

    public static boolean isValid(String cron) {
        if (cron == null || cron.isBlank()) return false;
        try {
            return CronExpression.isValidExpression(normalize(cron));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 从 from 起算下一次触发时间;无解返回 null。 */
    public static LocalDateTime next(String cron, LocalDateTime from) {
        return CronExpression.parse(normalize(cron)).next(from);
    }
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=CronSupportTest`
Expected: Tests run: 7, Failures: 0。

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/CronSupport.java \
        sync-api/src/test/java/com/sync/api/service/CronSupportTest.java
git commit -m "feat(scheduler): CronSupport cron 规范化/校验/下次触发(TDD)"
```

---

## Task 4: TestSuiteService 批次创建泛化(TDD)

抽 `startBatch`(suite/script 共用)、`recordNoDeviceBatch`(全离线失败批次),`runSuite` 改薄封装。

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/TestSuiteService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/TestSuiteServiceRunTest.java`(追加用例)

- [ ] **Step 1: 追加失败测试**

在 `TestSuiteServiceRunTest.java` 顶部 import 区追加:
```java
import com.sync.core.entity.SuiteRun;
import org.springframework.test.util.ReflectionTestUtils;
```
(`SuiteRun` 若已 import 则忽略。)在类体末尾(最后一个 `}` 前)追加两个用例:
```java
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
```

- [ ] **Step 2: 运行测试验证失败**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=TestSuiteServiceRunTest`
Expected: 编译失败(`startBatch` / `recordNoDeviceBatch` 不存在)。

- [ ] **Step 3: 实现 startBatch / recordNoDeviceBatch + 重构 runSuite**

在 `TestSuiteService.java` 中,把现有 `runSuite` 方法体整体替换为下面这一版(薄封装),并在其后新增两个方法:
```java
    /** 创建批次,为每台设备建 device-run 记录并异步分发。返回 suiteRunId。 */
    public String runSuite(Long suiteId, List<String> targetUdids) {
        TestSuite suite = suiteRepo.findById(suiteId).orElseThrow();
        List<Long> scriptIds = scriptIdsOf(suiteId);
        return startBatch(suite.getName(), suiteId, scriptIds, targetUdids, null);
    }

    /**
     * 统一的批次创建入口:suite 与单脚本共用。
     * @param suiteId         测试集 id;单脚本批次传 null
     * @param scheduledTaskId 来源定时任务 id;手动触发传 null
     */
    public String startBatch(String suiteName, Long suiteId, List<Long> orderedScriptIds,
                             List<String> targetUdids, Long scheduledTaskId) {
        String suiteRunId = UUID.randomUUID().toString();

        SuiteRun sr = new SuiteRun();
        sr.setSuiteRunId(suiteRunId);
        sr.setSuiteId(suiteId);
        sr.setSuiteName(suiteName);
        sr.setScheduledTaskId(scheduledTaskId);
        sr.setStatus("running");
        sr.setTotalDevices(targetUdids.size());
        sr.setStartedAt(LocalDateTime.now());
        suiteRunRepo.save(sr);

        for (String udid : targetUdids) {
            SuiteDeviceRun dr = new SuiteDeviceRun();
            dr.setSuiteRunId(suiteRunId);
            dr.setTargetUdid(udid);
            dr.setStatus("running");
            dr.setStartedAt(LocalDateTime.now());
            deviceRunRepo.save(dr);
        }
        // 经自引用代理分发,确保 @Async 切到 replayExecutor 异步池(每台设备一路并行)
        for (String udid : targetUdids) {
            self.replaySuiteForDevice(suiteRunId, udid, orderedScriptIds);
        }
        log.info("[Suite] Batch started suiteRunId={} suiteId={} scheduledTaskId={} devices={} scripts={}",
                suiteRunId, suiteId, scheduledTaskId, targetUdids.size(), orderedScriptIds.size());
        return suiteRunId;
    }

    /** 全部设备离线时记一条失败批次(0 设备),返回 suiteRunId。 */
    public String recordNoDeviceBatch(String suiteName, Long scheduledTaskId) {
        String suiteRunId = UUID.randomUUID().toString();
        SuiteRun sr = new SuiteRun();
        sr.setSuiteRunId(suiteRunId);
        sr.setSuiteId(null);
        sr.setSuiteName(suiteName);
        sr.setScheduledTaskId(scheduledTaskId);
        sr.setStatus("failed");
        sr.setTotalDevices(0);
        sr.setStartedAt(LocalDateTime.now());
        sr.setFinishedAt(LocalDateTime.now());
        suiteRunRepo.save(sr);
        log.warn("[Suite] No available device, recorded failed batch suiteRunId={} scheduledTaskId={}",
                suiteRunId, scheduledTaskId);
        return suiteRunId;
    }
```

> 注意:删除原 `runSuite` 里重复的建表/分发代码(已搬进 `startBatch`)。`SuiteRun` / `SuiteDeviceRun` / `TestSuite` / `LocalDateTime` / `UUID` 在该文件已 import,无需新增。

- [ ] **Step 4: 运行测试验证通过(含原有用例不回归)**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=TestSuiteServiceRunTest`
Expected: 原 5 个 + 新 2 个用例全部通过,Failures: 0。

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/TestSuiteService.java \
        sync-api/src/test/java/com/sync/api/service/TestSuiteServiceRunTest.java
git commit -m "feat(scheduler): TestSuiteService 批次创建泛化 startBatch/recordNoDeviceBatch(TDD)"
```

---

## Task 5: SchedulerService.fireOne(TDD,四分支)

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/SchedulerService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/SchedulerServiceTest.java`

- [ ] **Step 1: 写失败测试**

创建 `sync-api/src/test/java/com/sync/api/service/SchedulerServiceTest.java`:
```java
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

import java.util.List;
import java.util.Optional;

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
}
```

- [ ] **Step 2: 运行测试验证失败**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=SchedulerServiceTest`
Expected: 编译失败(`SchedulerService` 不存在)。

- [ ] **Step 3: 实现 SchedulerService(先只 fireOne + 构造,不加 @Scheduled)**

创建 `sync-api/src/main/java/com/sync/api/service/SchedulerService.java`:
```java
package com.sync.api.service;

import com.sync.core.entity.Device;
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ScheduledTask;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ScheduledTaskRepository;
import com.sync.core.repository.SuiteRunRepository;
import com.sync.core.service.DeviceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SchedulerService {

    private final ScheduledTaskRepository taskRepo;
    private final SuiteRunRepository      suiteRunRepo;
    private final DeviceService           deviceService;
    private final TestSuiteService        suiteService;
    private final ReplayScriptRepository  scriptRepo;

    /** 触发一个定时任务一次。public 以便单测与 tick 复用。 */
    public void fireOne(ScheduledTask task) {
        // 1) 跳过:上次批次仍在跑
        if (suiteRunRepo.existsByScheduledTaskIdAndStatus(task.getId(), "running")) {
            log.info("[Scheduler] skip taskId={} '{}' — 上次批次仍在运行", task.getId(), task.getName());
            return;
        }
        // 2) 过滤离线设备
        Set<String> online = deviceService.listOnlineDevices().stream()
                .map(Device::getUdid).collect(Collectors.toSet());
        List<String> udids = Arrays.stream(task.getTargetUdids().split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .filter(online::contains).toList();
        // 3) 全离线 → 失败批次
        if (udids.isEmpty()) {
            suiteService.recordNoDeviceBatch(task.getName(), task.getId());
            return;
        }
        // 4) 正常触发
        if ("suite".equals(task.getTargetType())) {
            List<Long> scriptIds = suiteService.scriptIdsOf(task.getTargetId());
            String suiteName = suiteService.getSuite(task.getTargetId()).getName();
            suiteService.startBatch(suiteName, task.getTargetId(), scriptIds, udids, task.getId());
        } else { // script
            Optional<ReplayScript> sc = scriptRepo.findById(task.getTargetId());
            if (sc.isEmpty()) {
                log.warn("[Scheduler] taskId={} 目标脚本 id={} 不存在,跳过", task.getId(), task.getTargetId());
                return;
            }
            suiteService.startBatch(sc.get().getName(), null, List.of(task.getTargetId()), udids, task.getId());
        }
    }
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=SchedulerServiceTest`
Expected: Tests run: 5, Failures: 0。

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/SchedulerService.java \
        sync-api/src/test/java/com/sync/api/service/SchedulerServiceTest.java
git commit -m "feat(scheduler): SchedulerService.fireOne 四分支(跳过/全离线/suite/script)(TDD)"
```

---

## Task 6: SchedulerService.tick 轮询 + next_fire_at 重算(TDD)

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/SchedulerService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/SchedulerServiceTest.java`(追加)

- [ ] **Step 1: 追加失败测试**

在 `SchedulerServiceTest.java` import 区追加:
```java
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;
```
在类体末尾追加:
```java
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
```

- [ ] **Step 2: 运行测试验证失败**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=SchedulerServiceTest`
Expected: 编译失败(`tick` 不存在)。

- [ ] **Step 3: 实现 tick**

在 `SchedulerService.java` 顶部 import 区追加:
```java
import org.springframework.scheduling.annotation.Scheduled;
import java.time.LocalDateTime;
```
在 `fireOne` 方法上方新增 `tick`:
```java
    /** 每 30 秒扫一遍启用任务,到点的触发并重算下次时间。 */
    @Scheduled(fixedDelay = 30_000)
    public void tick() {
        LocalDateTime now = LocalDateTime.now();
        for (ScheduledTask t : taskRepo.findByEnabledTrue()) {
            if (t.getNextFireAt() == null || t.getNextFireAt().isAfter(now)) continue;
            try {
                fireOne(t);
            } catch (RuntimeException e) {
                log.error("[Scheduler] fireOne failed taskId={}: {}", t.getId(), e.getMessage(), e);
            }
            try {
                t.setLastFireAt(now);
                t.setNextFireAt(CronSupport.next(t.getCron(), now));
                taskRepo.save(t);
            } catch (RuntimeException e) {
                log.error("[Scheduler] recompute next-fire failed taskId={} cron='{}': {}",
                        t.getId(), t.getCron(), e.getMessage());
            }
        }
    }
```

> 说明:坏 cron 在 `CronSupport.next` 抛异常,被内层 catch 吞掉只记日志,不影响循环里其它任务(对应 `tick_badCron_doesNotBreakOtherTasks`)。`@EnableScheduling` 已在 `SyncApiApplication` 开启,无需改动。

- [ ] **Step 4: 运行测试验证通过**

Run: `/opt/homebrew/bin/mvn -pl sync-api -am test -Dtest=SchedulerServiceTest`
Expected: Tests run: 8, Failures: 0。

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/SchedulerService.java \
        sync-api/src/test/java/com/sync/api/service/SchedulerServiceTest.java
git commit -m "feat(scheduler): tick 轮询触发 + cron 重算下次时间,坏 cron 隔离(TDD)"
```

---

## Task 7: ScheduledTaskController REST 接口

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/controller/ScheduledTaskController.java`

- [ ] **Step 1: 实现 Controller**

创建 `sync-api/src/main/java/com/sync/api/controller/ScheduledTaskController.java`:
```java
package com.sync.api.controller;

import com.sync.api.service.CronSupport;
import com.sync.core.entity.ScheduledTask;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ScheduledTaskRepository;
import com.sync.core.repository.TestSuiteRepository;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/scheduled-tasks")
@RequiredArgsConstructor
public class ScheduledTaskController {

    private final ScheduledTaskRepository taskRepo;
    private final TestSuiteRepository     suiteRepo;
    private final ReplayScriptRepository  scriptRepo;

    @GetMapping
    public List<ScheduledTask> list() {
        return taskRepo.findAllByOrderByIdDesc();
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody CreateRequest req) {
        if (req.getName() == null || req.getName().isBlank())
            return ResponseEntity.badRequest().body(Map.of("error", "name required"));
        if (!"suite".equals(req.getTargetType()) && !"script".equals(req.getTargetType()))
            return ResponseEntity.badRequest().body(Map.of("error", "invalid targetType"));
        if (!CronSupport.isValid(req.getCron()))
            return ResponseEntity.badRequest().body(Map.of("error", "invalid cron"));
        if (req.getTargetUdids() == null || req.getTargetUdids().isEmpty())
            return ResponseEntity.badRequest().body(Map.of("error", "targetUdids required"));
        boolean exists = "suite".equals(req.getTargetType())
                ? suiteRepo.existsById(req.getTargetId())
                : scriptRepo.existsById(req.getTargetId());
        if (!exists)
            return ResponseEntity.badRequest().body(Map.of("error", "target not found"));

        ScheduledTask t = new ScheduledTask();
        t.setName(req.getName());
        t.setTargetType(req.getTargetType());
        t.setTargetId(req.getTargetId());
        t.setCron(req.getCron());
        t.setTargetUdids(String.join(",", req.getTargetUdids()));
        t.setEnabled(true);
        t.setNextFireAt(CronSupport.next(req.getCron(), LocalDateTime.now()));
        t.setCreatedAt(LocalDateTime.now());
        return ResponseEntity.ok(taskRepo.save(t));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        taskRepo.deleteById(id);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{id}/enabled")
    public ResponseEntity<?> setEnabled(@PathVariable Long id, @RequestBody EnabledRequest req) {
        return taskRepo.findById(id).map(t -> {
            t.setEnabled(req.isEnabled());
            t.setNextFireAt(req.isEnabled()
                    ? CronSupport.next(t.getCron(), LocalDateTime.now())
                    : null);
            return ResponseEntity.ok(taskRepo.save(t));
        }).orElse(ResponseEntity.notFound().build());
    }

    @Data
    public static class CreateRequest {
        private String       name;
        private String       targetType;
        private Long         targetId;
        private String       cron;
        private List<String> targetUdids;
    }

    @Data
    public static class EnabledRequest {
        private boolean enabled;
    }
}
```

> `TestSuiteRepository` 与 `ReplayScriptRepository` 均在 sync-core,可直接注入(`SyncApiApplication` 扫描 `com.sync` 全包)。

- [ ] **Step 2: 全量编译 + 已有测试不回归**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests && /opt/homebrew/bin/mvn -pl sync-api test`
Expected: BUILD SUCCESS,全部测试通过。

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/controller/ScheduledTaskController.java
git commit -m "feat(scheduler): /api/scheduled-tasks 增删/启用停用接口 + cron 校验"
```

---

## Task 8: 前端类型 + API 封装

**Files:**
- Modify: `sync-frontend/src/types/index.ts`
- Create: `sync-frontend/src/api/scheduled.ts`

- [ ] **Step 1: types 加 ScheduledTask**

在 `sync-frontend/src/types/index.ts` 末尾追加:
```ts
export interface ScheduledTask {
  id: number
  name: string
  targetType: 'suite' | 'script'
  targetId: number
  cron: string
  targetUdids: string        // 后端返回逗号分隔串
  enabled: boolean
  nextFireAt: string | null
  lastFireAt: string | null
  createdAt: string
}
```

- [ ] **Step 2: 新建 api/scheduled.ts**

创建 `sync-frontend/src/api/scheduled.ts`:
```ts
import http from './http'
import type { ScheduledTask } from '../types'

export interface CreateScheduledTaskPayload {
  name: string
  targetType: 'suite' | 'script'
  targetId: number
  cron: string
  targetUdids: string[]
}

export const listScheduledTasks = (): Promise<ScheduledTask[]> =>
  http.get<ScheduledTask[]>('/scheduled-tasks').then(r => r.data)

export const createScheduledTask = (p: CreateScheduledTaskPayload): Promise<ScheduledTask> =>
  http.post<ScheduledTask>('/scheduled-tasks', p).then(r => r.data)

export const deleteScheduledTask = (id: number): Promise<void> =>
  http.delete(`/scheduled-tasks/${id}`).then(() => undefined)

export const setScheduledTaskEnabled = (id: number, enabled: boolean): Promise<ScheduledTask> =>
  http.patch<ScheduledTask>(`/scheduled-tasks/${id}/enabled`, { enabled }).then(r => r.data)
```

- [ ] **Step 3: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit`
Expected: 无错误(EXIT 0)。

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/types/index.ts sync-frontend/src/api/scheduled.ts
git commit -m "feat(scheduler): 前端 ScheduledTask 类型 + scheduled API 封装"
```

---

## Task 9: 前端 ScheduledTasksView + 路由 + 侧栏入口

**Files:**
- Create: `sync-frontend/src/views/ScheduledTasksView.vue`
- Modify: `sync-frontend/src/router/index.ts`
- Modify: `sync-frontend/src/App.vue`

- [ ] **Step 1: 新建视图**

创建 `sync-frontend/src/views/ScheduledTasksView.vue`:
```vue
<template>
  <div>
    <div class="toolbar">
      <h2 class="title">定时任务</h2>
      <div>
        <el-button @click="refresh">刷新</el-button>
        <el-button type="primary" @click="openCreate">新建</el-button>
      </div>
    </div>

    <el-table :data="tasks" v-loading="loading" style="width: 100%">
      <el-table-column prop="name" label="名称" />
      <el-table-column label="目标" width="220">
        <template #default="{ row }">{{ targetLabel(row) }}</template>
      </el-table-column>
      <el-table-column prop="cron" label="cron" width="140" />
      <el-table-column label="设备数" width="90">
        <template #default="{ row }">{{ udidCount(row.targetUdids) }}</template>
      </el-table-column>
      <el-table-column label="启用" width="90">
        <template #default="{ row }">
          <el-switch :model-value="row.enabled" @change="(v: boolean) => onToggle(row, v)" />
        </template>
      </el-table-column>
      <el-table-column prop="nextFireAt" label="下次触发" width="200" />
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="createVisible" title="新建定时任务" width="560px">
      <el-form label-width="90px">
        <el-form-item label="名称">
          <el-input v-model="form.name" placeholder="如:夜间登录回归" />
        </el-form-item>
        <el-form-item label="目标类型">
          <el-radio-group v-model="form.targetType" @change="form.targetId = undefined">
            <el-radio label="suite">测试集</el-radio>
            <el-radio label="script">单脚本</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="目标">
          <el-select v-model="form.targetId" placeholder="请选择" style="width: 100%">
            <el-option
              v-for="opt in targetOptions"
              :key="opt.id"
              :label="opt.name"
              :value="opt.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="cron">
          <el-input v-model="form.cron" placeholder="0 2 * * *" />
          <div class="hint">5 段标准 cron。例:每天 02:00 = <code>0 2 * * *</code>;每周一 09:30 = <code>30 9 * * 1</code></div>
        </el-form-item>
        <el-form-item label="设备">
          <el-select v-model="form.targetUdids" multiple placeholder="选择设备(在线)" style="width: 100%">
            <el-option
              v-for="d in devices"
              :key="d.udid"
              :label="`${d.model || d.udid} (${d.status})`"
              :value="d.udid"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" @click="onCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as schedApi from '../api/scheduled'
import { listSuites } from '../api/suites'
import { listScripts } from '../api/replay'
import { fetchDevices } from '../api/devices'
import type { ScheduledTask, Device } from '../types'

const tasks = ref<ScheduledTask[]>([])
const loading = ref(false)
const devices = ref<Device[]>([])
const suiteOptions = ref<{ id: number; name: string }[]>([])
const scriptOptions = ref<{ id: number; name: string }[]>([])

const createVisible = ref(false)
const form = ref<{
  name: string
  targetType: 'suite' | 'script'
  targetId: number | undefined
  cron: string
  targetUdids: string[]
}>({ name: '', targetType: 'suite', targetId: undefined, cron: '0 2 * * *', targetUdids: [] })

const targetOptions = computed(() =>
  form.value.targetType === 'suite' ? suiteOptions.value : scriptOptions.value,
)

function udidCount(s: string): number {
  return s ? s.split(',').filter(Boolean).length : 0
}
function targetLabel(row: ScheduledTask): string {
  const pool = row.targetType === 'suite' ? suiteOptions.value : scriptOptions.value
  const hit = pool.find(o => o.id === row.targetId)
  const typeName = row.targetType === 'suite' ? '测试集' : '脚本'
  return `${typeName} · ${hit ? hit.name : '#' + row.targetId}`
}

async function refresh() {
  loading.value = true
  try {
    tasks.value = await schedApi.listScheduledTasks()
  } finally {
    loading.value = false
  }
}

async function loadOptions() {
  const [suites, scripts, devs] = await Promise.all([listSuites(), listScripts(), fetchDevices()])
  suiteOptions.value = suites.map(s => ({ id: s.id, name: s.name }))
  scriptOptions.value = scripts.map(s => ({ id: s.id, name: s.name }))
  devices.value = devs
}

function openCreate() {
  form.value = { name: '', targetType: 'suite', targetId: undefined, cron: '0 2 * * *', targetUdids: [] }
  createVisible.value = true
}

async function onCreate() {
  if (!form.value.name || form.value.targetId == null || form.value.targetUdids.length === 0) {
    ElMessage.warning('请填写名称、目标和至少一台设备')
    return
  }
  try {
    await schedApi.createScheduledTask({
      name: form.value.name,
      targetType: form.value.targetType,
      targetId: form.value.targetId,
      cron: form.value.cron,
      targetUdids: form.value.targetUdids,
    })
    ElMessage.success('已创建')
    createVisible.value = false
    refresh()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.error ?? '创建失败')
  }
}

async function onToggle(row: ScheduledTask, enabled: boolean) {
  const updated = await schedApi.setScheduledTaskEnabled(row.id, enabled)
  row.enabled = updated.enabled
  row.nextFireAt = updated.nextFireAt
}

async function onDelete(row: ScheduledTask) {
  await ElMessageBox.confirm(`确认删除定时任务「${row.name}」?`, '提示', { type: 'warning' })
  await schedApi.deleteScheduledTask(row.id)
  ElMessage.success('已删除')
  refresh()
}

onMounted(async () => {
  await loadOptions()
  await refresh()
})
</script>

<style scoped>
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.title { color: #e2e8f0; font-size: 18px; margin: 0; }
.hint { color: #94a3b8; font-size: 12px; margin-top: 4px; }
.hint code { color: #a78bfa; }
</style>
```

> 依赖确认:`listSuites`(`api/suites.ts`)、`listScripts`(`api/replay.ts`)、`fetchDevices`(`api/devices.ts`)均已存在;`Device` 类型有 `udid/status/model` 字段。

- [ ] **Step 2: 路由加条目**

在 `sync-frontend/src/router/index.ts`:import 区追加
```ts
import ScheduledTasksView from '../views/ScheduledTasksView.vue'
```
routes 数组里 `{ path: '/suite-runs/:suiteRunId', ... }` 之后追加
```ts
    { path: '/scheduled-tasks', component: ScheduledTasksView },
```

- [ ] **Step 3: 侧栏加入口**

在 `sync-frontend/src/App.vue` 的 `<el-menu>` 里,`<el-menu-item index="/suite-runs">批次记录</el-menu-item>` 之后追加:
```html
        <el-menu-item index="/scheduled-tasks">定时任务</el-menu-item>
```

- [ ] **Step 4: 类型检查 + 构建**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit`
Expected: 无错误(EXIT 0)。

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/ScheduledTasksView.vue \
        sync-frontend/src/router/index.ts sync-frontend/src/App.vue
git commit -m "feat(scheduler): 前端定时任务视图 + 路由 + 侧栏入口"
```

---

## Task 10: 集成验证 + 冒烟(重启前先问用户)

**Files:** 无(仅验证)

- [ ] **Step 1: 后端全量测试**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests && /opt/homebrew/bin/mvn -pl sync-api test`
Expected: 全部测试通过(含 CronSupportTest 7、SchedulerServiceTest 8、TestSuiteServiceRunTest 7)。

- [ ] **Step 2: 前端构建**

Run: `cd /Users/mt/sync-platform/sync-frontend && npm run build`
Expected: 构建成功(含 vue-tsc 类型检查)。

- [ ] **Step 3: 询问用户是否重启 sync-api**

**停下来问用户**:"后端要重启 sync-api 才能加载新接口和调度器,现在重启吗?"
得到同意后再执行下一步。

- [ ] **Step 4: 重启 sync-api(获批后)**

Run: `/opt/homebrew/bin/mvn -pl sync-api spring-boot:run`(后台启动),等待启动日志出现 HTTP 8080 就绪。

- [ ] **Step 5: 冒烟验证**

1. `GET /api/scheduled-tasks` 返回 `[]`。
2. 用 `POST /api/scheduled-tasks` 建一条每分钟任务(确认设备 udid 用 `GET /api/devices` 在线的那台):
   ```bash
   curl -X POST http://localhost:8080/api/scheduled-tasks -H 'Content-Type: application/json' \
     -d '{"name":"冒烟-每分钟","targetType":"script","targetId":<已存在脚本id>,"cron":"* * * * *","targetUdids":["<在线udid>"]}'
   ```
   预期:返回任务对象,`nextFireAt` 为下一分钟。
3. 等 ≤90 秒,`GET /api/replay/suite-runs` 出现一条 `scheduledTaskId` 指向该任务的批次。
4. `PATCH /api/scheduled-tasks/{id}/enabled` body `{"enabled":false}` → `nextFireAt` 变 null;再等 1 分钟确认不再产生新批次。
5. 非法 cron:`POST` 带 `"cron":"nope"` → 400 且 body `{"error":"invalid cron"}`。
6. 前端打开 `/scheduled-tasks`:列表、新建弹窗、启用开关、删除均正常。
7. 清理:删除冒烟任务与其产生的批次。

- [ ] **Step 6: 最终确认**

所有冒烟项通过后,本功能完成。无新增 commit(本 Task 仅验证);如冒烟中发现并修了 bug,按修复内容单独 commit。

---

## Self-Review(已核对)

- **Spec 覆盖**:数据模型(T1/T2)、cron(T3)、批次泛化+全离线失败(T4)、四分支 fireOne+跳过(T5)、轮询+重算+坏 cron 隔离(T6)、API+cron 校验+启用停用(T7)、前端类型/API/视图/路由/入口(T8/T9)、集成冒烟含重启前先问(T10)。spec 各条均有对应 Task。
- **占位扫描**:无 TBD/TODO;所有代码步骤含完整代码与精确命令。
- **类型一致**:`startBatch(String, Long, List<Long>, List<String>, Long)` 在 T4 定义、T5 调用一致;`recordNoDeviceBatch(String, Long)` 一致;`existsByScheduledTaskIdAndStatus(Long, String)` T2 定义 / T5 用一致;`CronSupport.normalize/isValid/next` T3 定义、T6/T7 用一致;前端 `ScheduledTask`/`CreateScheduledTaskPayload` 字段在 T8 定义、T9 用一致。

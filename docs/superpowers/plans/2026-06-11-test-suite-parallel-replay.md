# 测试集 + 批量/并行回放 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让一组有序脚本(测试集)能同时下发到多台设备并行回放,每台设备独立按序跑完所有脚本,遇失败即停。

**Architecture:** 复用现有单脚本回放地基——"某脚本在某设备上跑一遍" = 一个 `ReplayRun`(repeatCount=1),只多打一个 `suite_run_id` 标签。先把 `replayAsync` 的执行体抽成可复用、可返回状态的 `executeScriptRun`;新增 `TestSuiteService` 负责测试集 CRUD 与并发编排(每设备一个 `@Async` 任务,内部串行调 `executeScriptRun`,fail-fast)。测试集级进度用轮询,单脚本级细节复用现有 SSE/报告。

**Tech Stack:** Spring Boot 3.2.5 + Java 17 + JPA/MySQL(sync-core 实体/仓库,sync-api 服务/控制器);Vue 3 + Vite + Pinia + Element Plus + TypeScript 前端。后端服务逻辑用 JUnit5 + Mockito 单测;前端用 vue-tsc 类型检查 + 浏览器手测。

---

## File Structure

**后端(改动)**
- `sync-core/.../entity/ReplayRun.java` — 加 `suiteRunId` 字段
- `sync-api/.../service/ReplayService.java` — 抽出 `executeScriptRun`,`replayAsync` 改为委托
- `sync-api/src/main/resources/schema.sql` — 新表 + ALTER
- `sync-api/.../controller/ReplayController.java` — 新增测试集/批次相关接口

**后端(新增)**
- `sync-core/.../entity/TestSuite.java` / `TestSuiteScript.java` / `SuiteRun.java` / `SuiteDeviceRun.java`
- `sync-core/.../repository/TestSuiteRepository.java` / `TestSuiteScriptRepository.java` / `SuiteRunRepository.java` / `SuiteDeviceRunRepository.java`
- `sync-api/.../config/AsyncConfig.java` — 有界线程池 `replayExecutor`
- `sync-api/.../service/TestSuiteService.java` — CRUD + 并发编排
- `sync-api/src/test/.../service/TestSuiteServiceCrudTest.java` / `TestSuiteServiceRunTest.java`

**前端(改动)**
- `sync-frontend/src/types/index.ts` — 新增类型
- `sync-frontend/src/router/index.ts` — 注册路由
- `sync-frontend/src/App.vue` — 导航入口「测试集」

**前端(新增)**
- `sync-frontend/src/api/suites.ts`
- `sync-frontend/src/views/SuitesView.vue` / `SuiteRunsView.vue` / `SuiteRunDetailView.vue`

---

## Task 1: 重构 ReplayService — 抽出 executeScriptRun(行为不变,回归安全网)

把 `replayAsync` 的方法体原样搬进新方法 `executeScriptRun`,返回最终状态字符串;`replayAsync` 改为薄壳委托。**不改任何 executeStep 逻辑**。现有三套 ReplayService 测试是这一步的护栏。

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`

- [ ] **Step 1: 把 `replayAsync` 改名为 `executeScriptRun` 并加 suiteRunId 参数 + 返回值**

将现有方法签名(`ReplayService.java:197-198`)
```java
    @Async
    public void replayAsync(Long scriptId, String targetUdid, String runId, int repeatCount) {
```
改为(去掉 `@Async`,加 `suiteRunId` 参数,返回 `String`):
```java
    public String executeScriptRun(Long scriptId, String targetUdid, String runId,
                                   String suiteRunId, int repeatCount) {
```

- [ ] **Step 2: 让新方法在创建 ReplayRun 时写入 suiteRunId**

在 `run.setStartedAt(LocalDateTime.now());`(约 `ReplayService.java:213`)之后、`runRepo.save(run);` 之前插入一行:
```java
        run.setStartedAt(LocalDateTime.now());
        run.setSuiteRunId(suiteRunId);   // 单脚本回放时为 null
        runRepo.save(run);
```

- [ ] **Step 3: 把三处早退 `return;` 改成返回状态字符串**

方法体内现有三个 `return;`(设备未找到约 `:225`;两处 `InterruptedException` 后约 `:328` 和 `:363`)分别改为:
- 设备未找到那处(状态已设为 "error"):`return "error";`
- 两处 interrupted(状态已设为 "error"):`return "error";`

方法末尾(原 `:421` 之后)新增返回:
```java
        log.info("[Replay] Finished runId={} script={} device={} status={}", runId, scriptId, targetUdid, finalStatus);
        return finalStatus;
    }
```

- [ ] **Step 4: 新增薄壳 `replayAsync` 委托给 `executeScriptRun`**

在 `executeScriptRun` 方法之前(约 `:196`,`// ── Replay execution` 注释下方、`cancelRun` 之后合适位置)新增:
```java
    @Async
    public void replayAsync(Long scriptId, String targetUdid, String runId, int repeatCount) {
        executeScriptRun(scriptId, targetUdid, runId, null, repeatCount);
    }
```

- [ ] **Step 5: 编译**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api -am compile`
Expected: BUILD SUCCESS(此时 `ReplayRun.setSuiteRunId` 尚不存在 → 会编译失败,见 Task 2;若想先验证语法,可临时注释 Step 2 那行。推荐直接进入 Task 2 后再统一编译。)

- [ ] **Step 6: 跑现有 ReplayService 回归测试(完成 Task 2 后执行)**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest='ReplayServiceAssertTest,ReplayServiceTapRetryTest,ReplayServiceUpdateTest'`
Expected: PASS(三套全绿 → 证明行为未变)

- [ ] **Step 7: Commit(与 Task 2 合并提交,见 Task 2 Step 5)**

---

## Task 2: ReplayRun 加 suite_run_id 字段 + schema

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/entity/ReplayRun.java`
- Modify: `sync-api/src/main/resources/schema.sql`

- [ ] **Step 1: 实体加字段**

在 `ReplayRun.java` 的 `targetUdid` 字段之后(约 `:27`)新增:
```java
    @Column(name = "suite_run_id", length = 64)
    private String suiteRunId;
```

- [ ] **Step 2: schema.sql 加列(建表内 + ALTER 迁移)**

在 `schema.sql` 的 `replay_runs` 建表语句里,`target_udid` 行之后(约 `:100`)加一列:
```sql
    suite_run_id  VARCHAR(64)  NULL COMMENT '所属测试集批次(单脚本回放为 NULL)',
```
并在文件末尾(`:128` 之后)追加迁移语句:
```sql
ALTER TABLE replay_runs
  ADD COLUMN IF NOT EXISTS suite_run_id VARCHAR(64) NULL COMMENT '所属测试集批次(单脚本回放为 NULL)';
```

- [ ] **Step 3: 编译**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api -am compile`
Expected: BUILD SUCCESS

- [ ] **Step 4: 跑 Task 1 Step 6 的回归测试**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest='ReplayServiceAssertTest,ReplayServiceTapRetryTest,ReplayServiceUpdateTest'`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/ReplayService.java \
        sync-core/src/main/java/com/sync/core/entity/ReplayRun.java \
        sync-api/src/main/resources/schema.sql
git commit -m "refactor(api): 抽出 executeScriptRun + ReplayRun 加 suite_run_id"
```

---

## Task 3: 新增测试集相关实体 + 建表

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/entity/TestSuite.java`
- Create: `sync-core/src/main/java/com/sync/core/entity/TestSuiteScript.java`
- Create: `sync-core/src/main/java/com/sync/core/entity/SuiteRun.java`
- Create: `sync-core/src/main/java/com/sync/core/entity/SuiteDeviceRun.java`
- Modify: `sync-api/src/main/resources/schema.sql`

- [ ] **Step 1: TestSuite 实体**

```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "test_suites")
public class TestSuite {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
```

- [ ] **Step 2: TestSuiteScript 实体**

```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

@Data
@Entity
@Table(name = "test_suite_scripts")
public class TestSuiteScript {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "suite_id", nullable = false)
    private Long suiteId;

    @Column(name = "script_id", nullable = false)
    private Long scriptId;

    @Column(name = "seq_order", nullable = false)
    private int seqOrder;
}
```

- [ ] **Step 3: SuiteRun 实体**

```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "suite_runs")
public class SuiteRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "suite_run_id", nullable = false, length = 64, unique = true)
    private String suiteRunId;

    @Column(name = "suite_id", nullable = false)
    private Long suiteId;

    @Column(name = "suite_name", nullable = false, length = 128)
    private String suiteName;

    /** running | done | stopped */
    @Column(nullable = false, length = 16)
    private String status = "running";

    @Column(name = "total_devices", nullable = false)
    private int totalDevices = 0;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
```

- [ ] **Step 4: SuiteDeviceRun 实体**

```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "suite_device_runs")
public class SuiteDeviceRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "suite_run_id", nullable = false, length = 64)
    private String suiteRunId;

    @Column(name = "target_udid", nullable = false, length = 64)
    private String targetUdid;

    /** running | passed | failed | stopped */
    @Column(nullable = false, length = 16)
    private String status = "running";

    @Column(name = "passed_scripts", nullable = false)
    private int passedScripts = 0;

    @Column(name = "failed_scripts", nullable = false)
    private int failedScripts = 0;

    @Column(name = "fail_reason", length = 512)
    private String failReason;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
```

- [ ] **Step 5: schema.sql 加四张表**

在 `schema.sql` 末尾追加:
```sql
-- 测试集(一组有序脚本)
CREATE TABLE IF NOT EXISTS test_suites (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS test_suite_scripts (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_id   BIGINT NOT NULL,
    script_id  BIGINT NOT NULL,
    seq_order  INT    NOT NULL COMMENT '集内执行顺序,从 0 开始',
    INDEX idx_test_suite_scripts_suite (suite_id)
);

-- 一次测试集回放批次
CREATE TABLE IF NOT EXISTS suite_runs (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_run_id  VARCHAR(64)  NOT NULL UNIQUE COMMENT 'UUID',
    suite_id      BIGINT       NOT NULL,
    suite_name    VARCHAR(128) NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'running' COMMENT 'running|done|stopped',
    total_devices INT          NOT NULL DEFAULT 0,
    started_at    DATETIME(3)  NOT NULL,
    finished_at   DATETIME(3),
    INDEX idx_suite_runs_suite (suite_id)
);

-- 批次里某台设备这一路的聚合状态
CREATE TABLE IF NOT EXISTS suite_device_runs (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_run_id   VARCHAR(64) NOT NULL,
    target_udid    VARCHAR(64) NOT NULL,
    status         VARCHAR(16) NOT NULL DEFAULT 'running' COMMENT 'running|passed|failed|stopped',
    passed_scripts INT         NOT NULL DEFAULT 0,
    failed_scripts INT         NOT NULL DEFAULT 0,
    fail_reason    VARCHAR(512),
    started_at     DATETIME(3) NOT NULL,
    finished_at    DATETIME(3),
    INDEX idx_suite_device_runs_run (suite_run_id)
);
```

- [ ] **Step 6: 编译**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core -am compile`
Expected: BUILD SUCCESS

- [ ] **Step 7: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-core/src/main/java/com/sync/core/entity/TestSuite.java \
        sync-core/src/main/java/com/sync/core/entity/TestSuiteScript.java \
        sync-core/src/main/java/com/sync/core/entity/SuiteRun.java \
        sync-core/src/main/java/com/sync/core/entity/SuiteDeviceRun.java \
        sync-api/src/main/resources/schema.sql
git commit -m "feat(core): 测试集/批次/设备路 四张表与实体"
```

---

## Task 4: 新增仓库 + ReplayRunRepository 扩展

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/repository/TestSuiteRepository.java`
- Create: `sync-core/src/main/java/com/sync/core/repository/TestSuiteScriptRepository.java`
- Create: `sync-core/src/main/java/com/sync/core/repository/SuiteRunRepository.java`
- Create: `sync-core/src/main/java/com/sync/core/repository/SuiteDeviceRunRepository.java`
- Modify: `sync-core/src/main/java/com/sync/core/repository/ReplayRunRepository.java`

- [ ] **Step 1: TestSuiteRepository**

```java
package com.sync.core.repository;

import com.sync.core.entity.TestSuite;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TestSuiteRepository extends JpaRepository<TestSuite, Long> {
}
```

- [ ] **Step 2: TestSuiteScriptRepository**

```java
package com.sync.core.repository;

import com.sync.core.entity.TestSuiteScript;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

public interface TestSuiteScriptRepository extends JpaRepository<TestSuiteScript, Long> {
    List<TestSuiteScript> findBySuiteIdOrderBySeqOrder(Long suiteId);

    @Transactional
    void deleteBySuiteId(Long suiteId);
}
```

- [ ] **Step 3: SuiteRunRepository**

```java
package com.sync.core.repository;

import com.sync.core.entity.SuiteRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;

public interface SuiteRunRepository extends JpaRepository<SuiteRun, Long> {
    Optional<SuiteRun> findBySuiteRunId(String suiteRunId);
    List<SuiteRun> findAllByOrderByStartedAtDesc();

    @Transactional
    void deleteBySuiteRunId(String suiteRunId);
}
```

- [ ] **Step 4: SuiteDeviceRunRepository**

```java
package com.sync.core.repository;

import com.sync.core.entity.SuiteDeviceRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;

public interface SuiteDeviceRunRepository extends JpaRepository<SuiteDeviceRun, Long> {
    List<SuiteDeviceRun> findBySuiteRunId(String suiteRunId);
    Optional<SuiteDeviceRun> findBySuiteRunIdAndTargetUdid(String suiteRunId, String targetUdid);

    @Transactional
    void deleteBySuiteRunId(String suiteRunId);
}
```

- [ ] **Step 5: ReplayRunRepository 加两个查询**

在 `ReplayRunRepository.java` 接口体内(`deleteByRunId` 之后)新增:
```java
    List<ReplayRun> findBySuiteRunId(String suiteRunId);
    List<ReplayRun> findBySuiteRunIdAndTargetUdidOrderByStartedAtAsc(String suiteRunId, String targetUdid);
```

- [ ] **Step 6: 编译**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core -am compile`
Expected: BUILD SUCCESS

- [ ] **Step 7: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-core/src/main/java/com/sync/core/repository/
git commit -m "feat(core): 测试集/批次仓库 + ReplayRun 按 suiteRunId 查询"
```

---

## Task 5: 有界线程池 replayExecutor

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/config/AsyncConfig.java`

- [ ] **Step 1: AsyncConfig**

```java
package com.sync.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Configuration
public class AsyncConfig {

    /** 测试集并行回放专用有界池,避免一次选 N 台设备导致线程暴涨。 */
    @Bean("replayExecutor")
    public Executor replayExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("replay-suite-");
        executor.initialize();
        return executor;
    }
}
```

- [ ] **Step 2: 编译**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api -am compile`
Expected: BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/config/AsyncConfig.java
git commit -m "feat(api): 测试集并行回放有界线程池 replayExecutor"
```

---

## Task 6: TestSuiteService CRUD(TDD)

先写测试再实现。CRUD 采用与 `ReplayService.updateScript` 一致的"删光重建"模式。

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/TestSuiteService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/TestSuiteServiceCrudTest.java`

- [ ] **Step 1: 先建最小可编译的 TestSuiteService 骨架(让测试能引用)**

```java
package com.sync.api.service;

import com.sync.core.entity.*;
import com.sync.core.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class TestSuiteService {

    private final TestSuiteRepository        suiteRepo;
    private final TestSuiteScriptRepository  suiteScriptRepo;
    private final SuiteRunRepository         suiteRunRepo;
    private final SuiteDeviceRunRepository   deviceRunRepo;
    private final ReplayRunRepository        runRepo;
    private final ReplayService              replayService;

    private final Set<String> cancelledSuiteRuns = Collections.newSetFromMap(new ConcurrentHashMap<>());
    /** key = suiteRunId|udid → 当前正在跑的子 runId,用于停止时把取消传播给在飞的脚本 */
    private final Map<String, String> currentChildRunId = new ConcurrentHashMap<>();

    // ── 测试集 CRUD ──────────────────────────────────────────────────────────

    public TestSuite createSuite(String name, List<Long> scriptIds) {
        TestSuite suite = new TestSuite();
        suite.setName(name);
        suite = suiteRepo.save(suite);
        saveSuiteScripts(suite.getId(), scriptIds);
        log.info("[Suite] Created id={} name='{}' scripts={}", suite.getId(), name,
                scriptIds == null ? 0 : scriptIds.size());
        return suite;
    }

    public List<TestSuite> listSuites() {
        return suiteRepo.findAll();
    }

    public List<Long> scriptIdsOf(Long suiteId) {
        return suiteScriptRepo.findBySuiteIdOrderBySeqOrder(suiteId).stream()
                .map(TestSuiteScript::getScriptId)
                .toList();
    }

    public TestSuite getSuite(Long id) {
        return suiteRepo.findById(id).orElseThrow();
    }

    public TestSuite updateSuite(Long id, String name, List<Long> scriptIds) {
        TestSuite suite = suiteRepo.findById(id).orElseThrow();
        if (name != null) suite.setName(name);
        suite = suiteRepo.save(suite);
        suiteScriptRepo.deleteBySuiteId(id);
        saveSuiteScripts(id, scriptIds);
        log.info("[Suite] Updated id={} name='{}'", id, suite.getName());
        return suite;
    }

    public void deleteSuite(Long id) {
        suiteScriptRepo.deleteBySuiteId(id);
        suiteRepo.deleteById(id);
        log.info("[Suite] Deleted id={}", id);
    }

    private void saveSuiteScripts(Long suiteId, List<Long> scriptIds) {
        if (scriptIds == null) return;
        int order = 0;
        for (Long sid : scriptIds) {
            TestSuiteScript link = new TestSuiteScript();
            link.setSuiteId(suiteId);
            link.setScriptId(sid);
            link.setSeqOrder(order++);
            suiteScriptRepo.save(link);
        }
    }
}
```

- [ ] **Step 2: 写 CRUD 失败测试**

```java
package com.sync.api.service;

import com.sync.core.entity.TestSuite;
import com.sync.core.entity.TestSuiteScript;
import com.sync.core.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TestSuiteServiceCrudTest {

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
        lenient().when(suiteRepo.save(any())).thenAnswer(inv -> {
            TestSuite s = inv.getArgument(0);
            if (s.getId() == null) s.setId(1L);
            return s;
        });
    }

    @Test
    void createSuite_savesOrderedScripts() {
        service.createSuite("回归集", List.of(10L, 11L, 12L));

        ArgumentCaptor<TestSuiteScript> cap = ArgumentCaptor.forClass(TestSuiteScript.class);
        verify(suiteScriptRepo, times(3)).save(cap.capture());
        List<TestSuiteScript> saved = cap.getAllValues();
        assertEquals(10L, saved.get(0).getScriptId());
        assertEquals(0,   saved.get(0).getSeqOrder());
        assertEquals(12L, saved.get(2).getScriptId());
        assertEquals(2,   saved.get(2).getSeqOrder());
    }

    @Test
    void updateSuite_clearsAndRebuilds() {
        TestSuite existing = new TestSuite();
        existing.setId(1L);
        existing.setName("旧名");
        when(suiteRepo.findById(1L)).thenReturn(Optional.of(existing));

        TestSuite result = service.updateSuite(1L, "新名", List.of(20L, 21L));

        assertEquals("新名", result.getName());
        verify(suiteScriptRepo).deleteBySuiteId(1L);
        verify(suiteScriptRepo, times(2)).save(any());
    }

    @Test
    void deleteSuite_removesScriptsThenSuite() {
        service.deleteSuite(1L);
        verify(suiteScriptRepo).deleteBySuiteId(1L);
        verify(suiteRepo).deleteById(1L);
    }

    @Test
    void scriptIdsOf_returnsOrdered() {
        TestSuiteScript a = new TestSuiteScript(); a.setScriptId(20L); a.setSeqOrder(0);
        TestSuiteScript b = new TestSuiteScript(); b.setScriptId(21L); b.setSeqOrder(1);
        when(suiteScriptRepo.findBySuiteIdOrderBySeqOrder(1L)).thenReturn(List.of(a, b));

        assertEquals(List.of(20L, 21L), service.scriptIdsOf(1L));
    }
}
```

- [ ] **Step 3: 跑测试确认通过(骨架已实现 CRUD)**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest='TestSuiteServiceCrudTest'`
Expected: PASS(4 个用例全绿)

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/TestSuiteService.java \
        sync-api/src/test/java/com/sync/api/service/TestSuiteServiceCrudTest.java
git commit -m "feat(api): TestSuiteService 测试集 CRUD(TDD)"
```

---

## Task 7: TestSuiteService 并发编排 + 取消(TDD)

新增 `runSuite`(分发)、`replaySuiteForDevice`(每设备一路,fail-fast)、`stopSuiteRun`、`deleteSuiteRun`、`getSuiteRunDetail` 等。单测里直接同步调用 `replaySuiteForDevice`(Mockito 测试无 Spring 代理,`@Async` 不生效→同步执行),用 mock 的 `replayService.executeScriptRun` 返回值驱动分支。

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/TestSuiteService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/TestSuiteServiceRunTest.java`

- [ ] **Step 1: 在 TestSuiteService 末尾(CRUD 之后、`saveSuiteScripts` 之前的右花括号内)追加编排代码**

```java
    // ── 批量/并行回放 ──────────────────────────────────────────────────────────

    /** 创建批次,为每台设备建 device-run 记录并异步分发。返回 suiteRunId。 */
    public String runSuite(Long suiteId, List<String> targetUdids) {
        TestSuite suite = suiteRepo.findById(suiteId).orElseThrow();
        List<Long> scriptIds = scriptIdsOf(suiteId);
        String suiteRunId = UUID.randomUUID().toString();

        SuiteRun sr = new SuiteRun();
        sr.setSuiteRunId(suiteRunId);
        sr.setSuiteId(suiteId);
        sr.setSuiteName(suite.getName());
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
        // 分发(代理生效时走 replayExecutor 异步池)
        for (String udid : targetUdids) {
            replaySuiteForDevice(suiteRunId, udid, scriptIds);
        }
        log.info("[Suite] Run started suiteRunId={} devices={} scripts={}",
                suiteRunId, targetUdids.size(), scriptIds.size());
        return suiteRunId;
    }

    /** 一台设备按序跑完测试集所有脚本,遇失败/停止即停(fail-fast)。 */
    @Async("replayExecutor")
    public void replaySuiteForDevice(String suiteRunId, String targetUdid, List<Long> orderedScriptIds) {
        SuiteDeviceRun dr = deviceRunRepo.findBySuiteRunIdAndTargetUdid(suiteRunId, targetUdid)
                .orElseThrow();
        int passed = 0, failed = 0;
        String deviceStatus = "passed";
        String failReason = null;
        String key = suiteRunId + "|" + targetUdid;

        for (Long scriptId : orderedScriptIds) {
            if (cancelledSuiteRuns.contains(suiteRunId)) {
                deviceStatus = "stopped";
                break;
            }
            String childRunId = UUID.randomUUID().toString();
            currentChildRunId.put(key, childRunId);
            String result = replayService.executeScriptRun(scriptId, targetUdid, childRunId, suiteRunId, 1);
            if ("done".equals(result)) {
                passed++;
            } else {
                failed++;
                deviceStatus = "stopped".equals(result) ? "stopped" : "failed";
                failReason = "脚本 #" + scriptId + " 结果=" + result;
                break; // fail-fast
            }
        }
        currentChildRunId.remove(key);

        dr.setPassedScripts(passed);
        dr.setFailedScripts(failed);
        dr.setStatus(deviceStatus);
        dr.setFailReason(failReason);
        dr.setFinishedAt(LocalDateTime.now());
        deviceRunRepo.save(dr);

        maybeFinishSuiteRun(suiteRunId);
    }

    /** 当某批次所有设备路都进入终态时,收敛 suite_runs.status。幂等。 */
    private void maybeFinishSuiteRun(String suiteRunId) {
        List<SuiteDeviceRun> all = deviceRunRepo.findBySuiteRunId(suiteRunId);
        boolean anyRunning = all.stream().anyMatch(d -> "running".equals(d.getStatus()));
        if (anyRunning) return;
        suiteRunRepo.findBySuiteRunId(suiteRunId).ifPresent(sr -> {
            boolean anyStopped = all.stream().anyMatch(d -> "stopped".equals(d.getStatus()));
            sr.setStatus(anyStopped ? "stopped" : "done");
            sr.setFinishedAt(LocalDateTime.now());
            suiteRunRepo.save(sr);
        });
    }

    /** 停止整个批次:标记取消集,并把取消传播给每台设备在飞的子 run。 */
    public void stopSuiteRun(String suiteRunId) {
        cancelledSuiteRuns.add(suiteRunId);
        for (SuiteDeviceRun dr : deviceRunRepo.findBySuiteRunId(suiteRunId)) {
            String childRunId = currentChildRunId.get(suiteRunId + "|" + dr.getTargetUdid());
            if (childRunId != null) replayService.cancelRun(childRunId);
        }
        log.info("[Suite] Stop requested suiteRunId={}", suiteRunId);
    }

    public List<SuiteRun> listSuiteRuns() {
        return suiteRunRepo.findAllByOrderByStartedAtDesc();
    }

    public Optional<SuiteRun> findSuiteRun(String suiteRunId) {
        return suiteRunRepo.findBySuiteRunId(suiteRunId);
    }

    public List<SuiteDeviceRun> deviceRunsOf(String suiteRunId) {
        return deviceRunRepo.findBySuiteRunId(suiteRunId);
    }

    /** 某设备路对应的各脚本子 run(供前端下钻报告)。 */
    public List<ReplayRun> scriptRunsOf(String suiteRunId, String targetUdid) {
        return runRepo.findBySuiteRunIdAndTargetUdidOrderByStartedAtAsc(suiteRunId, targetUdid);
    }

    /** 删除批次:级联删每个子 run 的 rounds/logs,再删 device-runs 与 suite-run 自身。 */
    public void deleteSuiteRun(String suiteRunId) {
        cancelledSuiteRuns.remove(suiteRunId);
        for (ReplayRun r : runRepo.findBySuiteRunId(suiteRunId)) {
            replayService.deleteRun(r.getRunId());
        }
        deviceRunRepo.deleteBySuiteRunId(suiteRunId);
        suiteRunRepo.deleteBySuiteRunId(suiteRunId);
        log.info("[Suite] Deleted suiteRunId={}", suiteRunId);
    }
```

注意:需在文件 import 区已有 `com.sync.core.entity.*` 与 `com.sync.core.repository.*`(Step 1 骨架已含),`ReplayRun` 在 `com.sync.core.entity` 包内,无需额外 import。

- [ ] **Step 2: 写编排失败测试**

```java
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
}
```

- [ ] **Step 3: 跑编排测试**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest='TestSuiteServiceRunTest'`
Expected: PASS(5 个用例全绿)

- [ ] **Step 4: 全量后端测试(确认 ReplayService 回归仍绿)**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test`
Expected: PASS(含 ReplayServiceAssert/TapRetry/Update + 两套 TestSuiteService)

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/TestSuiteService.java \
        sync-api/src/test/java/com/sync/api/service/TestSuiteServiceRunTest.java
git commit -m "feat(api): TestSuiteService 并发编排+fail-fast+停止(TDD)"
```

---

## Task 8: ReplayController 新增测试集/批次接口

复用现有 `@RequestMapping("/api/replay")`,在 `ReplayController` 内追加。

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`

- [ ] **Step 1: 注入 TestSuiteService**

把构造注入字段(`ReplayController.java:28-30`)改为追加一个:
```java
    private final ReplayService        replayService;
    private final ReplayStepLogService stepLogService;
    private final ImageTempStore       imageTempStore;
    private final TestSuiteService     suiteService;
```

- [ ] **Step 2: 在 `// ── DTOs` 注释之前(约 `:179`)追加接口方法**

```java
    // ── 测试集 CRUD ──────────────────────────────────────────────────────────

    @GetMapping("/suites")
    public List<Map<String, Object>> listSuites() {
        return suiteService.listSuites().stream().map(s -> {
            Map<String, Object> m = new HashMap<>();
            m.put("id", s.getId());
            m.put("name", s.getName());
            m.put("createdAt", s.getCreatedAt());
            m.put("scriptCount", suiteService.scriptIdsOf(s.getId()).size());
            return m;
        }).toList();
    }

    @PostMapping("/suites")
    public Map<String, Object> createSuite(@RequestBody SuiteRequest req) {
        var s = suiteService.createSuite(req.getName(), req.getScriptIds());
        return Map.of("id", s.getId(), "name", s.getName());
    }

    @GetMapping("/suites/{id}")
    public ResponseEntity<Map<String, Object>> getSuite(@PathVariable Long id) {
        try {
            var s = suiteService.getSuite(id);
            Map<String, Object> m = new HashMap<>();
            m.put("id", s.getId());
            m.put("name", s.getName());
            m.put("createdAt", s.getCreatedAt());
            m.put("scriptIds", suiteService.scriptIdsOf(id));
            return ResponseEntity.ok(m);
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PutMapping("/suites/{id}")
    public ResponseEntity<Void> updateSuite(@PathVariable Long id, @RequestBody SuiteRequest req) {
        try {
            suiteService.updateSuite(id, req.getName(), req.getScriptIds());
            return ResponseEntity.noContent().build();
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @DeleteMapping("/suites/{id}")
    public ResponseEntity<Void> deleteSuite(@PathVariable Long id) {
        suiteService.deleteSuite(id);
        return ResponseEntity.noContent().build();
    }

    // ── 批量/并行回放 ──────────────────────────────────────────────────────────

    @PostMapping("/suites/{id}/run")
    public ResponseEntity<Map<String, String>> runSuite(@PathVariable Long id,
                                                        @RequestBody RunSuiteRequest req) {
        if (req.getTargetUdids() == null || req.getTargetUdids().isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        String suiteRunId = suiteService.runSuite(id, req.getTargetUdids());
        return ResponseEntity.ok(Map.of("suiteRunId", suiteRunId));
    }

    @GetMapping("/suite-runs")
    public List<com.sync.core.entity.SuiteRun> listSuiteRuns() {
        return suiteService.listSuiteRuns();
    }

    @GetMapping("/suite-runs/{suiteRunId}")
    public ResponseEntity<Map<String, Object>> getSuiteRun(@PathVariable String suiteRunId) {
        return suiteService.findSuiteRun(suiteRunId)
                .map(sr -> {
                    List<Map<String, Object>> devices = suiteService.deviceRunsOf(suiteRunId).stream()
                            .map(dr -> {
                                Map<String, Object> dm = new HashMap<>();
                                dm.put("deviceRun", dr);
                                dm.put("scriptRuns", suiteService.scriptRunsOf(suiteRunId, dr.getTargetUdid()));
                                return dm;
                            }).toList();
                    Map<String, Object> result = new HashMap<>();
                    result.put("suiteRun", sr);
                    result.put("devices", devices);
                    return ResponseEntity.ok(result);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/suite-runs/{suiteRunId}/stop")
    public ResponseEntity<Map<String, String>> stopSuiteRun(@PathVariable String suiteRunId) {
        suiteService.stopSuiteRun(suiteRunId);
        return ResponseEntity.ok(Map.of("status", "stopping", "suiteRunId", suiteRunId));
    }

    @DeleteMapping("/suite-runs/{suiteRunId}")
    public ResponseEntity<Void> deleteSuiteRun(@PathVariable String suiteRunId) {
        suiteService.deleteSuiteRun(suiteRunId);
        return ResponseEntity.noContent().build();
    }
```

- [ ] **Step 3: 在 DTO 区(`ReplayRequest` 之后,约 `:208`)追加两个请求体**

```java
    @Data
    public static class SuiteRequest {
        private String     name;
        private List<Long> scriptIds;
    }

    @Data
    public static class RunSuiteRequest {
        private List<String> targetUdids;
    }
```

- [ ] **Step 4: 编译**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api -am compile`
Expected: BUILD SUCCESS

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/controller/ReplayController.java
git commit -m "feat(api): 测试集 CRUD + 批量回放/批次查询接口"
```

---

## Task 9: 前端类型 + suites API

**Files:**
- Modify: `sync-frontend/src/types/index.ts`
- Create: `sync-frontend/src/api/suites.ts`

- [ ] **Step 1: types/index.ts 末尾追加**

```typescript
// ── Test Suite & 并行回放 ──────────────────────────────────────────────────────

export interface SuiteSummary {
  id: number
  name: string
  createdAt: string
  scriptCount: number
}

export interface SuiteDetail {
  id: number
  name: string
  createdAt: string
  scriptIds: number[]
}

export interface SuiteRun {
  id: number
  suiteRunId: string
  suiteId: number
  suiteName: string
  status: 'running' | 'done' | 'stopped'
  totalDevices: number
  startedAt: string
  finishedAt: string | null
}

export interface SuiteDeviceRun {
  id: number
  suiteRunId: string
  targetUdid: string
  status: 'running' | 'passed' | 'failed' | 'stopped'
  passedScripts: number
  failedScripts: number
  failReason: string | null
  startedAt: string
  finishedAt: string | null
}

export interface SuiteRunDeviceDetail {
  deviceRun: SuiteDeviceRun
  scriptRuns: ReplayRun[]
}

export interface SuiteRunDetail {
  suiteRun: SuiteRun
  devices: SuiteRunDeviceDetail[]
}
```

- [ ] **Step 2: api/suites.ts**

```typescript
import http from './http'
import type { SuiteSummary, SuiteDetail, SuiteRun, SuiteRunDetail } from '../types'

export const listSuites = (): Promise<SuiteSummary[]> =>
  http.get<SuiteSummary[]>('/replay/suites').then(r => r.data)

export const getSuite = (id: number): Promise<SuiteDetail> =>
  http.get<SuiteDetail>(`/replay/suites/${id}`).then(r => r.data)

export const createSuite = (name: string, scriptIds: number[]): Promise<{ id: number }> =>
  http.post<{ id: number; name: string }>('/replay/suites', { name, scriptIds }).then(r => r.data)

export const updateSuite = (id: number, name: string, scriptIds: number[]): Promise<void> =>
  http.put(`/replay/suites/${id}`, { name, scriptIds }).then(() => undefined)

export const deleteSuite = (id: number): Promise<void> =>
  http.delete(`/replay/suites/${id}`).then(() => undefined)

export const runSuite = (id: number, targetUdids: string[]): Promise<{ suiteRunId: string }> =>
  http.post<{ suiteRunId: string }>(`/replay/suites/${id}/run`, { targetUdids }).then(r => r.data)

export const listSuiteRuns = (): Promise<SuiteRun[]> =>
  http.get<SuiteRun[]>('/replay/suite-runs').then(r => r.data)

export const getSuiteRun = (suiteRunId: string): Promise<SuiteRunDetail> =>
  http.get<SuiteRunDetail>(`/replay/suite-runs/${suiteRunId}`).then(r => r.data)

export const stopSuiteRun = (suiteRunId: string): Promise<void> =>
  http.post(`/replay/suite-runs/${suiteRunId}/stop`).then(() => undefined)

export const deleteSuiteRun = (suiteRunId: string): Promise<void> =>
  http.delete(`/replay/suite-runs/${suiteRunId}`).then(() => undefined)
```

- [ ] **Step 3: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b`
Expected: exit 0(无错误)

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/types/index.ts sync-frontend/src/api/suites.ts
git commit -m "feat(web): 测试集/批次 类型与 API"
```

---

## Task 10: 路由 + 导航入口

**Files:**
- Modify: `sync-frontend/src/router/index.ts`
- Modify: `sync-frontend/src/App.vue`

- [ ] **Step 1: 注册三条路由**

`router/index.ts` 顶部 import 区追加:
```typescript
import SuitesView from '../views/SuitesView.vue'
import SuiteRunsView from '../views/SuiteRunsView.vue'
import SuiteRunDetailView from '../views/SuiteRunDetailView.vue'
```
`routes` 数组里 `{ path: '/record', component: RecordView },` 之后追加:
```typescript
    { path: '/suites', component: SuitesView },
    { path: '/suite-runs', component: SuiteRunsView },
    { path: '/suite-runs/:suiteRunId', component: SuiteRunDetailView },
```

- [ ] **Step 2: App.vue 加导航项**

在 `<el-menu>` 内 `<el-menu-item index="/replay">回放脚本</el-menu-item>` 之后追加:
```html
        <el-menu-item index="/suites">测试集</el-menu-item>
        <el-menu-item index="/suite-runs">批次记录</el-menu-item>
```

- [ ] **Step 3: 类型检查(此时三个 View 尚未创建 → 预期失败,先建占位再校验)**

先创建三个最小占位 SFC,避免 import 报错(Task 11-13 会补全内容):
```bash
cd /Users/mt/sync-platform/sync-frontend/src/views
printf '%s\n' '<template><div>测试集</div></template>' > SuitesView.vue
printf '%s\n' '<template><div>批次记录</div></template>' > SuiteRunsView.vue
printf '%s\n' '<template><div>批次详情</div></template>' > SuiteRunDetailView.vue
```
Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b`
Expected: exit 0

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/router/index.ts sync-frontend/src/App.vue \
        sync-frontend/src/views/SuitesView.vue \
        sync-frontend/src/views/SuiteRunsView.vue \
        sync-frontend/src/views/SuiteRunDetailView.vue
git commit -m "feat(web): 测试集导航入口与路由(占位视图)"
```

---

## Task 11: SuitesView — 测试集管理

列出测试集;新建/编辑弹窗(多选脚本 + 上下移重排);运行弹窗(勾选在线设备 → 跳批次详情)。

**Files:**
- Modify: `sync-frontend/src/views/SuitesView.vue`(覆盖占位内容)

- [ ] **Step 1: 写完整 SFC**

```vue
<template>
  <div>
    <div class="toolbar">
      <h2 class="title">测试集</h2>
      <el-button type="primary" @click="openCreate">新建测试集</el-button>
    </div>

    <el-table :data="suites" v-loading="loading" style="width: 100%">
      <el-table-column prop="name" label="名称" />
      <el-table-column prop="scriptCount" label="脚本数" width="100" />
      <el-table-column prop="createdAt" label="创建时间" width="200" />
      <el-table-column label="操作" width="260">
        <template #default="{ row }">
          <el-button size="small" type="success" @click="openRun(row)">运行</el-button>
          <el-button size="small" @click="openEdit(row)">编辑</el-button>
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 新建/编辑弹窗 -->
    <el-dialog v-model="editVisible" :title="editId ? '编辑测试集' : '新建测试集'" width="640px">
      <el-form label-width="80px">
        <el-form-item label="名称">
          <el-input v-model="editName" placeholder="测试集名称" />
        </el-form-item>
        <el-form-item label="脚本">
          <div class="script-picker">
            <div class="avail">
              <div class="picker-label">可选脚本</div>
              <el-checkbox-group v-model="pickedIds">
                <div v-for="s in allScripts" :key="s.id" class="pick-row">
                  <el-checkbox :value="s.id">{{ s.name }}</el-checkbox>
                </div>
              </el-checkbox-group>
            </div>
            <div class="ordered">
              <div class="picker-label">执行顺序(选中项)</div>
              <div v-for="(sid, idx) in orderedIds" :key="sid" class="ord-row">
                <span class="ord-idx">{{ idx + 1 }}</span>
                <span class="ord-name">{{ scriptName(sid) }}</span>
                <el-button size="small" text :disabled="idx === 0" @click="moveUp(idx)">↑</el-button>
                <el-button size="small" text :disabled="idx === orderedIds.length - 1" @click="moveDown(idx)">↓</el-button>
              </div>
              <div v-if="orderedIds.length === 0" class="empty-hint">未选择脚本</div>
            </div>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!canSave" @click="onSave">保存</el-button>
      </template>
    </el-dialog>

    <!-- 运行弹窗 -->
    <el-dialog v-model="runVisible" title="运行测试集" width="560px">
      <div class="run-hint">选择要并行回放的在线设备:</div>
      <el-checkbox-group v-model="runUdids">
        <div v-for="d in onlineDevices" :key="d.udid" class="dev-row">
          <el-checkbox :value="d.udid">{{ d.brand }} {{ d.model }} · {{ d.udid }}</el-checkbox>
        </div>
      </el-checkbox-group>
      <div v-if="onlineDevices.length === 0" class="empty-hint">暂无在线设备</div>
      <template #footer>
        <el-button @click="runVisible = false">取消</el-button>
        <el-button type="success" :disabled="runUdids.length === 0" @click="onRun">开始回放</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as suiteApi from '../api/suites'
import { listScripts } from '../api/replay'
import { useDeviceStore } from '../stores/useDeviceStore'
import type { SuiteSummary, ReplayScript } from '../types'

const router = useRouter()
const deviceStore = useDeviceStore()

const suites = ref<SuiteSummary[]>([])
const allScripts = ref<ReplayScript[]>([])
const loading = ref(false)

const editVisible = ref(false)
const editId = ref<number | null>(null)
const editName = ref('')
const pickedIds = ref<number[]>([])      // 复选框选中集合(无序)
const orderedIds = ref<number[]>([])     // 维护顺序的列表

const runVisible = ref(false)
const runSuiteId = ref<number | null>(null)
const runUdids = ref<string[]>([])

const onlineDevices = computed(() => deviceStore.devices.filter(d => d.status === 'online'))
const canSave = computed(() => editName.value.trim().length > 0 && orderedIds.value.length > 0)

function scriptName(id: number): string {
  return allScripts.value.find(s => s.id === id)?.name ?? `#${id}`
}

// pickedIds 变化时同步 orderedIds:新增追加末尾,移除则剔除,保留既有顺序
function syncOrder() {
  const set = new Set(pickedIds.value)
  orderedIds.value = orderedIds.value.filter(id => set.has(id))
  for (const id of pickedIds.value) {
    if (!orderedIds.value.includes(id)) orderedIds.value.push(id)
  }
}

function moveUp(idx: number) {
  if (idx <= 0) return
  const arr = orderedIds.value
  ;[arr[idx - 1], arr[idx]] = [arr[idx], arr[idx - 1]]
}
function moveDown(idx: number) {
  const arr = orderedIds.value
  if (idx >= arr.length - 1) return
  ;[arr[idx + 1], arr[idx]] = [arr[idx], arr[idx + 1]]
}

async function refresh() {
  loading.value = true
  try {
    suites.value = await suiteApi.listSuites()
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editId.value = null
  editName.value = ''
  pickedIds.value = []
  orderedIds.value = []
  editVisible.value = true
}

async function openEdit(row: SuiteSummary) {
  const detail = await suiteApi.getSuite(row.id)
  editId.value = row.id
  editName.value = detail.name
  orderedIds.value = [...detail.scriptIds]
  pickedIds.value = [...detail.scriptIds]
  editVisible.value = true
}

async function onSave() {
  syncOrder()
  if (editId.value) {
    await suiteApi.updateSuite(editId.value, editName.value.trim(), orderedIds.value)
    ElMessage.success('已更新')
  } else {
    await suiteApi.createSuite(editName.value.trim(), orderedIds.value)
    ElMessage.success('已创建')
  }
  editVisible.value = false
  refresh()
}

async function onDelete(row: SuiteSummary) {
  await ElMessageBox.confirm(`确认删除测试集「${row.name}」?`, '提示', { type: 'warning' })
  await suiteApi.deleteSuite(row.id)
  ElMessage.success('已删除')
  refresh()
}

function openRun(row: SuiteSummary) {
  runSuiteId.value = row.id
  runUdids.value = []
  runVisible.value = true
}

async function onRun() {
  if (!runSuiteId.value) return
  const { suiteRunId } = await suiteApi.runSuite(runSuiteId.value, runUdids.value)
  runVisible.value = false
  router.push(`/suite-runs/${suiteRunId}`)
}

// pickedIds 改变时同步顺序(运行时调用 onSave 也会 sync,这里保证 UI 即时)
import { watch } from 'vue'
watch(pickedIds, syncOrder)

onMounted(async () => {
  await deviceStore.fetchAll()
  allScripts.value = await listScripts()
  refresh()
})
</script>

<style scoped>
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.title { color: #e2e8f0; font-size: 18px; margin: 0; }
.script-picker { display: flex; gap: 16px; width: 100%; }
.avail, .ordered { flex: 1; border: 1px solid #1e40af; border-radius: 6px; padding: 10px; max-height: 280px; overflow-y: auto; }
.picker-label { color: #94a3b8; font-size: 12px; margin-bottom: 8px; }
.pick-row, .ord-row { display: flex; align-items: center; gap: 6px; padding: 2px 0; }
.ord-idx { color: #a78bfa; width: 18px; }
.ord-name { flex: 1; color: #e2e8f0; font-size: 13px; }
.dev-row { padding: 4px 0; }
.run-hint { color: #94a3b8; margin-bottom: 10px; }
.empty-hint { color: #64748b; font-size: 13px; padding: 8px 0; }
</style>
```

- [ ] **Step 2: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b`
Expected: exit 0

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/SuitesView.vue
git commit -m "feat(web): SuitesView 测试集管理(增删改+多选重排+运行)"
```

---

## Task 12: SuiteRunsView — 批次历史

**Files:**
- Modify: `sync-frontend/src/views/SuiteRunsView.vue`(覆盖占位内容)

- [ ] **Step 1: 写完整 SFC**

```vue
<template>
  <div>
    <div class="toolbar">
      <h2 class="title">批次记录</h2>
      <el-button @click="refresh">刷新</el-button>
    </div>

    <el-table :data="runs" v-loading="loading" style="width: 100%">
      <el-table-column prop="suiteName" label="测试集" />
      <el-table-column prop="totalDevices" label="设备数" width="100" />
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="startedAt" label="开始时间" width="200" />
      <el-table-column label="操作" width="240">
        <template #default="{ row }">
          <el-button size="small" type="primary" @click="goDetail(row)">详情</el-button>
          <el-button size="small" v-if="row.status === 'running'" type="warning" @click="onStop(row)">停止</el-button>
          <el-button size="small" type="danger" :disabled="row.status === 'running'" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as suiteApi from '../api/suites'
import type { SuiteRun } from '../types'

const router = useRouter()
const runs = ref<SuiteRun[]>([])
const loading = ref(false)

function statusType(s: string): 'success' | 'danger' | 'warning' | 'info' {
  if (s === 'done') return 'success'
  if (s === 'stopped') return 'warning'
  if (s === 'running') return 'info'
  return 'info'
}
function statusLabel(s: string): string {
  return { running: '进行中', done: '完成', stopped: '已停止' }[s] ?? s
}

async function refresh() {
  loading.value = true
  try {
    runs.value = await suiteApi.listSuiteRuns()
  } finally {
    loading.value = false
  }
}

function goDetail(row: SuiteRun) {
  router.push(`/suite-runs/${row.suiteRunId}`)
}

async function onStop(row: SuiteRun) {
  await suiteApi.stopSuiteRun(row.suiteRunId)
  ElMessage.success('停止指令已发送')
  refresh()
}

async function onDelete(row: SuiteRun) {
  await ElMessageBox.confirm('确认删除该批次记录(含子回放)?', '提示', { type: 'warning' })
  await suiteApi.deleteSuiteRun(row.suiteRunId)
  ElMessage.success('已删除')
  refresh()
}

onMounted(refresh)
</script>

<style scoped>
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.title { color: #e2e8f0; font-size: 18px; margin: 0; }
</style>
```

- [ ] **Step 2: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b`
Expected: exit 0

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/SuiteRunsView.vue
git commit -m "feat(web): SuiteRunsView 批次历史列表"
```

---

## Task 13: SuiteRunDetailView — 批次详情(每设备卡片 + 轮询 + 下钻报告)

**Files:**
- Modify: `sync-frontend/src/views/SuiteRunDetailView.vue`(覆盖占位内容)

- [ ] **Step 1: 写完整 SFC**

```vue
<template>
  <div>
    <div class="toolbar">
      <h2 class="title">批次详情</h2>
      <div>
        <el-tag v-if="detail" :type="statusType(detail.suiteRun.status)">
          {{ statusLabel(detail.suiteRun.status) }}
        </el-tag>
        <el-button style="margin-left: 12px" @click="$router.push('/suite-runs')">返回</el-button>
      </div>
    </div>

    <div v-if="detail" class="meta">
      测试集:<strong>{{ detail.suiteRun.suiteName }}</strong> ·
      设备 {{ detail.suiteRun.totalDevices }} 台 ·
      开始 {{ detail.suiteRun.startedAt }}
    </div>

    <div class="device-grid" v-if="detail">
      <div v-for="dev in detail.devices" :key="dev.deviceRun.targetUdid" class="device-card">
        <div class="card-head">
          <span class="udid">{{ dev.deviceRun.targetUdid }}</span>
          <el-tag size="small" :type="devStatusType(dev.deviceRun.status)">
            {{ devStatusLabel(dev.deviceRun.status) }}
          </el-tag>
        </div>
        <div class="progress">
          第 {{ dev.deviceRun.passedScripts + dev.deviceRun.failedScripts }}/{{ dev.scriptRuns.length || '?' }} 脚本 ·
          通过 {{ dev.deviceRun.passedScripts }} · 失败 {{ dev.deviceRun.failedScripts }}
        </div>
        <div v-if="dev.deviceRun.failReason" class="fail-reason">{{ dev.deviceRun.failReason }}</div>
        <div class="script-list">
          <div v-for="run in dev.scriptRuns" :key="run.runId" class="script-row">
            <el-tag size="small" :type="run.status === 'done' ? 'success' : run.status === 'error' ? 'danger' : 'info'">
              {{ runStatusLabel(run.status) }}
            </el-tag>
            <span class="script-name">{{ run.scriptName }}</span>
            <el-button size="small" text type="primary" @click="openReport(run.runId)">报告</el-button>
          </div>
        </div>
      </div>
    </div>

    <!-- 单脚本报告下钻弹窗(复用现有 getReport) -->
    <el-dialog v-model="reportVisible" title="回放报告" width="720px">
      <div v-if="report">
        <div class="report-head">
          {{ report.run.scriptName }} · 状态 {{ report.run.status }} ·
          通过轮 {{ report.run.passedRounds }} / 失败轮 {{ report.run.failedRounds }}
        </div>
        <el-table :data="report.logs" size="small" max-height="420">
          <el-table-column prop="stepIdx" label="#" width="50" />
          <el-table-column prop="actionType" label="动作" width="90" />
          <el-table-column prop="params" label="参数" />
          <el-table-column label="结果" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'ok' ? 'success' : 'danger'">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="durationMs" label="耗时(ms)" width="100" />
        </el-table>
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { useRoute } from 'vue-router'
import * as suiteApi from '../api/suites'
import { getReport } from '../api/replay'
import type { SuiteRunDetail, ReplayRun, ReplayRound, ReplayStepLog } from '../types'

const route = useRoute()
const suiteRunId = route.params.suiteRunId as string

const detail = ref<SuiteRunDetail | null>(null)
const reportVisible = ref(false)
const report = ref<{ run: ReplayRun; rounds: ReplayRound[]; logs: ReplayStepLog[] } | null>(null)
let timer: number | undefined

function statusType(s: string): 'success' | 'warning' | 'info' {
  if (s === 'done') return 'success'
  if (s === 'stopped') return 'warning'
  return 'info'
}
function statusLabel(s: string): string {
  return { running: '进行中', done: '完成', stopped: '已停止' }[s] ?? s
}
function devStatusType(s: string): 'success' | 'danger' | 'warning' | 'info' {
  return { passed: 'success', failed: 'danger', stopped: 'warning', running: 'info' }[s] as any ?? 'info'
}
function devStatusLabel(s: string): string {
  return { running: '运行中', passed: '通过', failed: '失败', stopped: '已停止' }[s] ?? s
}
function runStatusLabel(s: string): string {
  return { running: '进行中', done: '通过', error: '失败', stopped: '停止' }[s] ?? s
}

async function refresh() {
  detail.value = await suiteApi.getSuiteRun(suiteRunId)
  // 批次结束则停止轮询
  if (detail.value && detail.value.suiteRun.status !== 'running' && timer) {
    clearInterval(timer)
    timer = undefined
  }
}

async function openReport(runId: string) {
  report.value = await getReport(runId)
  reportVisible.value = true
}

onMounted(async () => {
  await refresh()
  if (detail.value && detail.value.suiteRun.status === 'running') {
    timer = window.setInterval(refresh, 2000)
  }
})

onUnmounted(() => { if (timer) clearInterval(timer) })
</script>

<style scoped>
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; }
.title { color: #e2e8f0; font-size: 18px; margin: 0; }
.meta { color: #94a3b8; font-size: 13px; margin-bottom: 16px; }
.device-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 12px; }
.device-card { background: #0f172a; border: 1px solid #1e40af; border-radius: 8px; padding: 14px; }
.card-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; }
.udid { color: #e2e8f0; font-size: 13px; font-weight: 600; }
.progress { color: #94a3b8; font-size: 12px; margin-bottom: 6px; }
.fail-reason { color: #ef4444; font-size: 12px; margin-bottom: 6px; }
.script-list { margin-top: 6px; }
.script-row { display: flex; align-items: center; gap: 8px; padding: 3px 0; }
.script-name { flex: 1; color: #cbd5e1; font-size: 12px; }
.report-head { color: #94a3b8; font-size: 13px; margin-bottom: 10px; }
</style>
```

- [ ] **Step 2: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b`
Expected: exit 0

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/SuiteRunDetailView.vue
git commit -m "feat(web): SuiteRunDetailView 批次详情(设备卡片+轮询+报告下钻)"
```

---

## Task 14: 集成验证 + 冒烟(需重启 sync-api — 先与用户确认时机)

**Files:** 无(仅验证)

- [ ] **Step 1: 全量后端测试**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test`
Expected: PASS(全绿)

- [ ] **Step 2: 全量前端类型检查 + 构建**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b && npm run build`
Expected: exit 0

- [ ] **Step 3: 与用户确认是否重启 sync-api**

⚠️ 用户此前约束"先做但是别重启服务"。集成冒烟需要重启 sync-api 以加载新表/接口/线程池。**先暂停并询问用户**是否现在重启,得到许可后再继续 Step 4。

- [ ] **Step 4: 重启 sync-api(获许可后)**

按项目惯例重启 sync-api(确认 schema.sql 的 ALTER/CREATE 已对运行库生效;若运行库非自动建表,手动执行 schema.sql 中本期新增的 CREATE/ALTER)。

- [ ] **Step 5: 浏览器手测(golden path + 边界)**

在 https://localhost:5173/ :
1. 「测试集」→ 新建,选 2 个脚本,上下移调顺序,保存。
2. 编辑该测试集,确认顺序/选中回显正确。
3. 「运行」→ 勾选 ≥2 台在线设备 → 跳批次详情,确认每设备卡片轮询刷新、进度递增。
4. 制造一个会失败的脚本验证 fail-fast:某设备某脚本失败后,该设备状态=失败且后续脚本不再执行;其他设备不受影响。
5. 运行中点「停止」,确认设备转为「已停止」、批次状态收敛为「已停止」。
6. 点单脚本「报告」,确认复用的报告弹窗能显示步骤日志。
7. 批次记录页删除一条已结束批次,确认列表刷新且对应 replay 任务一并清除。

- [ ] **Step 6: 最终提交(若手测中有修补)**

```bash
cd /Users/mt/sync-platform
git add -A
git commit -m "test: 测试集并行回放集成验证与修补"
```

---

## 自检结论

- **Spec §1 数据模型**:Task 2(replay_runs.suite_run_id)+ Task 3(四张表/实体)+ Task 4(仓库)覆盖。
- **Spec §2 执行层**:Task 1(抽 executeScriptRun)+ Task 5(replayExecutor)+ Task 7(replaySuiteForDevice/fail-fast/取消/收敛)覆盖。
- **Spec §3 后端接口**:Task 8 覆盖全部 suites/suite-runs 接口;下钻复用现有 report 接口。
- **Spec §4 前端**:Task 9(类型/API)+ Task 10(导航/路由)+ Task 11/12/13(三视图)覆盖;独立导航入口、多选重排(上下按钮无拖拽库)、轮询、报告下钻齐备。
- **Spec §5 测试**:Task 1/2/7 保证现有 ReplayService 测试回归全绿;Task 6/7 新增 CRUD 与编排 Mockito 单测(fail-fast/全通过/取消/收敛/设备独立);Task 14 前端 vue-tsc + 浏览器冒烟 + 集成。
- **类型一致性**:`executeScriptRun(Long, String, String, String, int)` 在 Task 1 定义,Task 7 与测试调用签名一致;`runSuite`/`replaySuiteForDevice`/`stopSuiteRun`/`scriptRunsOf`/`deviceRunsOf`/`findSuiteRun` 命名在 Service(Task 6/7)与 Controller(Task 8)间一致;前端 `SuiteSummary`/`SuiteDetail`/`SuiteRun`/`SuiteRunDetail` 在 types(Task 9)定义,api(Task 9)与视图(Task 11-13)引用一致。
- **占位扫描**:无 TODO/TBD;每个 code step 含完整代码。

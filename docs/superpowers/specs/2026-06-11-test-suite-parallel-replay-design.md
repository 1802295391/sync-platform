# 测试集 + 批量/并行回放 — 设计文档

日期: 2026-06-11
状态: 已批准设计,待写实现计划

## 背景与目标

录制回放平台目前一次只能在**单设备**上跑**单脚本**:`POST /api/replay/run` 携带 `scriptId` + `targetUdid`,`@Async` 起一个 `replayAsync`,产出一个 `ReplayRun`。没有"把多个脚本串成一组按序跑"的概念,也没有"同一组用例在多台设备上同时跑"的并发回放。

本功能(扩展路线图 #2)引入两件事:

- **测试集(Test Suite)**:一组有序脚本,作为一个可复用、可命名的回放单元。
- **批量/并行回放**:把一个测试集**同时**下发到多台设备,每台设备独立按序跑完该测试集的所有脚本。

复用已有的 master/slave 调度与单脚本回放执行地基,不重写 `executeStep` 的逐步逻辑。

### v1 范围(经确认)

- **并行模型**:同一套测试集(同一组脚本)在**多设备同时跑**;不做"不同脚本分发到不同设备"的切分。
- **失败策略**:**遇失败即停**——某设备上某脚本失败,该设备立即停止后续脚本(fail-fast);设备之间互不影响。
- **重复次数**:v1 测试集里每个脚本**每设备跑一遍**(`repeatCount=1`);单脚本回放原有的 repeatCount 不动。

**不做**:跨设备脚本切分、失败继续/重试策略、测试集级 repeatCount、定时触发(那是路线图 #3)。

## 数据模型

### 新增表

```
test_suites
  id            BIGINT PK AUTO_INCREMENT
  name          VARCHAR
  created_at    DATETIME

test_suite_scripts                -- 测试集与脚本的有序关联
  id            BIGINT PK AUTO_INCREMENT
  suite_id      BIGINT  FK -> test_suites.id
  script_id     BIGINT  FK -> replay_scripts.id
  seq_order     INT                          -- 集内执行顺序

suite_runs                         -- 一次测试集回放(一次"运行批次")
  id            BIGINT PK AUTO_INCREMENT
  suite_run_id  VARCHAR(64) UNIQUE           -- UUID,对外标识
  suite_id      BIGINT
  suite_name    VARCHAR                      -- 冗余快照,便于历史展示
  status        VARCHAR   -- running | done | stopped
  total_devices INT
  started_at    DATETIME
  finished_at   DATETIME

suite_device_runs                  -- 批次里"某台设备"这一路的聚合状态
  id              BIGINT PK AUTO_INCREMENT
  suite_run_id    VARCHAR(64)                -- = suite_runs.suite_run_id
  target_udid     VARCHAR
  status          VARCHAR  -- running | passed | failed | stopped
  passed_scripts  INT
  failed_scripts  INT
  fail_reason     VARCHAR                    -- fail-fast 时记录失败脚本/原因
  started_at      DATETIME
  finished_at     DATETIME
```

### 改动现有表

```
ALTER TABLE replay_runs ADD COLUMN suite_run_id VARCHAR(64) NULL;
```

**关键复用**:测试集里"某脚本在某设备上跑一遍"= **一个 `ReplayRun`(`repeatCount=1`)**,只是多打了一个 `suite_run_id` 标签。这样底层的 ReplayRun / ReplayRound / ReplayStepLog、单次报告、单次 SSE 全部原样复用,suite 层只是聚合 + 编排。单脚本回放的 `replay_runs.suite_run_id` 为 NULL,行为完全不变。

## 后端设计

### 执行层重构(逻辑搬家,不改行为)

从现有 `replayAsync(...)` 方法体中抽出核心:

```java
// 返回 "done" | "error" | "stopped";逻辑从 replayAsync 原样搬来,不改 executeStep
String executeScriptRun(Long scriptId, String runId, String targetUdid,
                        String suiteRunId, int repeatCount)
```

- 原 `replayAsync` 改为薄壳:委托 `executeScriptRun(scriptId, runId, targetUdid, null, repeatCount)`(单脚本路径,suiteRunId=null,行为不变)。
- `ReplayRun` 落库时带上 `suiteRunId`(单脚本时为 null)。

### 测试集编排

```java
@Async("replayExecutor")
void replaySuiteForDevice(String suiteRunId, String targetUdid, List<Long> orderedScriptIds)
```

- 一台设备一个该任务;内部按 `seq_order` 顺序遍历脚本,逐个 `executeScriptRun(scriptId, 新runId, udid, suiteRunId, 1)`。
- **fail-fast**:某脚本返回非 `"done"`(error/stopped),立即停止该设备后续脚本,写 `suite_device_runs.status = failed`(或 stopped)、`fail_reason`,`break`。
- 每跑完一个脚本累加 `passed_scripts` / `failed_scripts`。
- 设备全部脚本跑完且无失败 → `status = passed`。
- 各设备任务独立,一台失败不影响其他设备。
- 所有设备任务结束后(或末次回收时)把 `suite_runs.status` 由 running 收敛为 done/stopped,写 `finished_at`。

### 线程池

当前无自定义 executor bean,`@Async` 走默认 `SimpleAsyncTaskExecutor`(无界,每次新线程)。新增**有界** `ThreadPoolTaskExecutor` bean `replayExecutor`(core=4 / max=8 / 有界队列),供测试集并发回放使用,避免一次选 N 台设备时线程暴涨。

### 取消/停止

- 新增 `cancelledSuiteRuns`(Set)。停止某 suiteRun 时加入该集合。
- `replaySuiteForDevice` 每跑下一个脚本前检查该集合;命中则把当前/后续逻辑当作 stopped 处理,并把正在跑的子 `runId` 注入现有的 `cancelledRuns`,复用单脚本已有的取消通道中止当前脚本。
- 设备路因停止结束 → `suite_device_runs.status = stopped`。

### 进度获取

- 测试集级进度用**轮询**(不新增 SSE):前端定时拉 `GET /suite-runs/{suiteRunId}` 拿各设备聚合状态。
- 单脚本级实时细节**复用现有 per-run SSE 与报告**(drill-down 时用子 runId)。

### 接口(均挂 `/api/replay`)

测试集 CRUD:
- `GET    /suites`            列表
- `POST   /suites`            创建(name + 有序 scriptIds)
- `GET    /suites/{id}`       详情
- `PUT    /suites/{id}`       更新(改名 + 重排/增删脚本)
- `DELETE /suites/{id}`       删除

回放与批次:
- `POST   /suites/{id}/run`            body `{targetUdids:[]}` → `{suiteRunId}`;为每台设备起一个 `replaySuiteForDevice`
- `GET    /suite-runs`                 批次历史列表
- `GET    /suite-runs/{suiteRunId}`    批次详情(含各 `suite_device_runs`)——前端轮询此接口
- `POST   /suite-runs/{suiteRunId}/stop`   停止整个批次
- `DELETE /suite-runs/{suiteRunId}`    删除批次记录

下钻复用现有单脚本接口:`/tasks/{runId}/report`、`/run/{runId}/stream`、`/run/{runId}/step/{idx}/image`。

## 前端设计

### 导航

新增**独立导航入口「测试集」**(与「设备」「会话」「回放」并列),不塞进 ReplayView 标签页。

### SuitesView.vue — 测试集管理

- 测试集列表(名称、脚本数、创建时间)。
- 新建/编辑弹窗:多选脚本 + 上/下移重排(不引入拖拽库,用上下按钮)。
- "运行"弹窗:勾选在线设备(复用设备在线状态) → 调 `POST /suites/{id}/run` → 跳转到批次详情。

### SuiteRunsView.vue — 批次历史

- 列出历史批次(测试集名、设备数、状态、时间),进行中可停止,可删除,可进入详情。

### SuiteRunDetailView.vue — 批次详情

- 每台设备一张卡片:机型 / udid、状态、进度「第 i/N 脚本」、通过/失败计数。
- 运行中**轮询刷新**(定时拉 `GET /suite-runs/{suiteRunId}`)。
- 展开某设备 → 该设备各脚本结果 → 点进去**复用现有单脚本报告**(子 runId)。

### API

`sync-frontend/src/api/replay.ts` 新增 suite CRUD、`runSuite`、`listSuiteRuns`、`getSuiteRun`、`stopSuiteRun`、`deleteSuiteRun`;TS 类型补 `TestSuite` / `SuiteRun` / `SuiteDeviceRun`。

## 测试

- **回归安全网**:现有 `ReplayService` 测试(Assert / TapRetry / Update 等)在执行层重构后必须保持全绿——这是"逻辑搬家不改行为"的护栏。
- **新增 Mockito 单测**:
  - 测试集 CRUD(创建/更新重排/删除)。
  - 编排:用 Mockito spy 桩掉 `executeScriptRun`,验证
    - **fail-fast**:脚本 2 返回 error → 脚本 3 不被调用,设备状态 = failed,`fail_reason` 已写;
    - **全通过**:三个脚本均 done → 设备 passed,`passed_scripts=3`;
    - **取消**:停止后设备状态 = stopped;
    - **设备独立性**:一台失败不影响另一台的执行。
- **前端**:`npx vue-tsc -b` 类型检查 + 项目惯例的浏览器手测。
- **集成冒烟**:最后做一次真机端到端(需重启 sync-api 加载新接口/线程池)——**重启时机先与用户确认**,不擅自重启服务。

## 不在本期范围(后续可做)

- 定时触发测试集(路线图 #3,如"每晚跑回归")。
- 跨设备脚本切分(把不同脚本分到不同设备分摊耗时)。
- 失败继续 / 失败重试 / 测试集级 repeatCount。
- 测试集级聚合报告导出(路线图 #4 报告持久化的一部分)。

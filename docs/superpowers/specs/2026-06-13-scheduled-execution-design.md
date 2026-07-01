# 定时执行(Scheduled Execution)设计

- 日期:2026-06-13
- 范围:sync-platform 路线图 #3「定时执行」,配合已完成的 #2「测试集 + 批量/并行回放」实现"每晚跑回归"。
- 不含:通知、编辑、立即执行、cron 高级/预设模式、动态 TaskScheduler、iOS。

## 1. 背景与目标

当前平台一次回放需手动触发(`POST /api/replay/run` 单脚本,或测试集批次 `runSuite`),无任何调度能力(后端仅 `ImageTempStore` 有 `@Scheduled` 做图片清理)。目标是让用户配置「到点自动起一个批次」,无人值守跑回归,结果落入现有批次历史 `/suite-runs`。

## 2. 需求(已与用户确认)

| 维度 | 决策 |
|---|---|
| 调度目标 | 测试集 或 单脚本(`targetType` ∈ {suite, script} + `targetId`) |
| 触发方式 | 标准 cron 表达式,用 Spring `CronExpression` 解析 |
| 设备选择 | 固定 udid 列表;到点过滤掉离线设备,只在在线子集上跑 |
| 全部离线 | 记一条 `status=failed` 的批次(留痕,不静默) |
| 重叠触发 | 上次批次仍在跑则**跳过**本次(记 skipped 日志) |
| 管理能力 | 增 / 删 / 启用停用开关;**不做**编辑、不做立即执行 |
| 通知 | 无,结果只落批次历史 |
| 执行模型 | 单个 DB 轮询器(`@Scheduled(fixedDelay=30s)`) |

**统一约定**:单脚本与测试集都走「批次(SuiteRun)」这套机制,单脚本即"只含一个脚本的批次"。设备过滤、跳过判断、批次历史展示全部复用,无需为单脚本另起一套。

## 3. 数据模型

### 3.1 新表 `scheduled_task`

| 列 | 类型 | 说明 |
|---|---|---|
| id | BIGINT PK AUTO_INCREMENT | |
| name | VARCHAR(128) NOT NULL | 任务名 |
| target_type | VARCHAR(16) NOT NULL | `suite` / `script` |
| target_id | BIGINT NOT NULL | 测试集 id 或脚本 id |
| cron | VARCHAR(64) NOT NULL | 标准 cron 表达式 |
| target_udids | TEXT NOT NULL | 逗号分隔的固定 udid 列表 |
| enabled | TINYINT NOT NULL DEFAULT 1 | 启用/停用开关 |
| next_fire_at | DATETIME NULL | 轮询器算出的下次触发时间;停用时置 null |
| last_fire_at | DATETIME NULL | 上次触发时间 |
| created_at | DATETIME NOT NULL | |

### 3.2 改 `suite_runs`

- `suite_id`:`NOT NULL` → **可空**(单脚本批次时为 null,`suite_name` 存脚本名)。
- 新增 `scheduled_task_id BIGINT NULL`:标记批次来源的定时任务,用于跳过判断与溯源。

> 注意 `SuiteRun` 实体当前 `suiteId` 为 `@Column(nullable=false)`,需改为可空;schema.sql 同步,并对运行库执行 ALTER。

## 4. 后端

### 4.1 实体与仓库(sync-core)
- 新增 `ScheduledTask` 实体 + `ScheduledTaskRepository`(派生方法:`findByEnabledTrue()`)。
- `SuiteRunRepository` 增 `existsByScheduledTaskIdAndStatus(Long, String)`(跳过判断)。

### 4.2 批次创建泛化(`TestSuiteService`)
抽内部方法:
```
String startBatch(String suiteName, Long suiteIdOrNull,
                  List<Long> orderedScriptIds, List<String> udids,
                  Long scheduledTaskId)
```
- 产出一个 SuiteRun(写 `scheduled_task_id`),为每台设备建 SuiteDeviceRun,经自引用代理异步分发(沿用现有 `replaySuiteForDevice`)。
- 现有 `runSuite(suiteId, udids)` 改成薄封装:查 `suiteName` 与 `scriptIdsOf(suiteId)` 后调 `startBatch(name, suiteId, scriptIds, udids, null)`。
- 单脚本:`startBatch(脚本名, null, List.of(scriptId), udids, taskId)`。

### 4.3 `SchedulerService`(新,sync-api)
`@Scheduled(fixedDelay=30_000)` 的 `tick()`:
1. `findByEnabledTrue()` 取所有启用任务。
2. 对 `next_fire_at != null && now ≥ next_fire_at` 的每条调 `fireOne(task)`;随后 `next_fire_at = CronExpression.parse(cron).next(now)`,`last_fire_at = now`,保存。
3. 单条 cron 解析异常:catch + warn,跳过该任务,不影响其它(防坏 cron 卡死整个 tick)。

`fireOne(task)`:
- **跳过判断**:`existsByScheduledTaskIdAndStatus(task.id, "running")` 为真 → 记 `[Scheduler] skip taskId=.. 上次仍在运行`,return。
- **设备过滤**:`task.targetUdids` ∩ `DeviceService.listOnlineDevices()` 的 udid 集。
- **全离线**:在线子集为空 → 直接建一条 `SuiteRun{status=failed, totalDevices=0, suiteName=任务名, scheduledTaskId=task.id, startedAt=now, finishedAt=now}`,不建任何 SuiteDeviceRun,不分发;原因("无可用设备")记入日志(`SuiteRun` 实体无 failReason 列,不落库),return。
- **正常**:按 `target_type` 求脚本列表(suite→`scriptIdsOf`,script→`List.of(targetId)` 且校验脚本存在)→ 调 `startBatch(...)`。

### 4.4 启用/停用
- 停用:`enabled=false`,`next_fire_at=null`。
- 启用:`enabled=true`,`next_fire_at = CronExpression.parse(cron).next(now)`。

## 5. API(`ScheduledTaskController`,`/api/scheduled-tasks`)

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/` | 列表(含 next_fire_at、last_fire_at) |
| POST | `/` | 新建;校验 cron 合法(`CronExpression.parse` 不抛异常)、target 存在 |
| DELETE | `/{id}` | 删除 |
| PATCH | `/{id}/enabled` | body `{enabled: bool}`,切换并重算/清空 next_fire_at |

新建请求体:`{name, targetType, targetId, cron, targetUdids: string[]}`。

## 6. 前端

- 新视图 `ScheduledTasksView.vue`,路由 `/scheduled-tasks`,侧栏入口「定时任务」。
- 表格列:名称 / 目标(类型 + 名称)/ cron / 设备数 / 启用(`el-switch`,切换调 PATCH)/ 下次触发 / 删除。
- 新建弹窗:名称、目标类型(测试集 / 脚本 单选)、目标(按类型联动下拉)、cron 输入(下方给常用示例如 `0 2 * * *` = 每天 02:00)、设备多选(取在线设备列表)。
- `api/scheduled.ts`:`listScheduledTasks / createScheduledTask / deleteScheduledTask / setEnabled` 薄封装。
- `types/index.ts` 增 `ScheduledTask` 类型。

## 7. 测试

**后端(TDD 优先)**
- `SchedulerService.fireOne` 四分支:正常触发 / 跳过(上次 running) / 全离线→failed 批次 / cron 重算 next_fire_at 正确。
- `startBatch` 泛化:suite 路径、script 路径各一测(确认单脚本批次 suiteId=null、suiteName=脚本名)。
- cron 非法 → 新建接口 400。
- 坏 cron 不影响 tick 中其它任务。

**集成 / 冒烟**
- 建一条 `* * * * *`(每分钟)任务 → 等待 → 批次出现在 `/suite-runs` 且 scheduled_task_id 正确。
- 停用后下一分钟不再触发。
- 重启 sync-api 后启用任务仍按 next_fire_at 恢复触发。

## 8. YAGNI(明确不做)

编辑任务、立即执行、失败通知、cron 预设/可视化、Quartz、Spring 动态 TaskScheduler。

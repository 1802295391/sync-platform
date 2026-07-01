# 录制后编辑已保存脚本 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让已保存的回放脚本支持"编辑步骤参数"和"删除单步",前端在 ReplayView 的步骤弹窗内完成,后端用一个整列表覆盖式 PUT 接口落库。

**Architecture:** 新增 `PUT /api/replay/scripts/{id}`,请求体携带脚本名 + 编辑后的完整步骤列表。`ReplayService.updateScript` 在事务里"读旧步骤→删光→按列表重建",重建时按 step `id` 把被查询接口剔除的 `imageTpl` 补回,保证 TAP_IMAGE 模板不丢。前端把现有只读步骤弹窗改成可编辑表单(每步按类型渲染控件 + 删除按钮 + 保存)。坐标 v1 只读;删到 0 步禁止保存。

**Tech Stack:** Spring Boot 3.2.5 / Java 17 / Maven 多模块(改动仅限 sync-api)、JUnit5 + Mockito;Vue3 + Vite + Element Plus + TypeScript。无 DB schema 变更。

**前置事实(已核实):**
- `ReplayService` 构造器有 **12** 个参数,顺序:`(scriptRepo, stepRepo, runRepo, roundRepo, stepLogRepo, adb, ocr, screenshot, deviceService, stepLogService, imageTempStore, objectMapper)`。
- 现有两个测试 `ReplayServiceAssertTest`、`ReplayServiceTapRetryTest` **已过时,当前编译不通过**(漏了第 5 个参数 `stepLogRepo`)。必须先修,否则 `mvn -pl sync-api test` 无法运行。
- sync-api 运行时用 `.m2` 里的 sync-core JAR;本计划不改 sync-core,故无需 `mvn install` sync-core,改完重启 sync-api 即可。
- 构建命令:`/opt/homebrew/bin/mvn`;前端类型检查 `npx vue-tsc -b`(见 package.json `build`)。

---

### Task 1: 修复过时的 ReplayService 测试(恢复编译基线)

**Files:**
- Modify: `sync-api/src/test/java/com/sync/api/service/ReplayServiceAssertTest.java`
- Modify: `sync-api/src/test/java/com/sync/api/service/ReplayServiceTapRetryTest.java`

- [ ] **Step 1: 确认当前测试编译失败**

Run: `cd /Users/mt/sync-platform && /opt/homebrew/bin/mvn -pl sync-api -am clean test-compile 2>&1 | grep -iE "BUILD|构造器|constructor"`
Expected: `BUILD FAILURE`,报 `ReplayService` 构造器参数列表长度不同(两个测试文件各一处)。

- [ ] **Step 2: 给 AssertTest 补 stepLogRepo mock 与构造器参数**

在 `ReplayServiceAssertTest.java` 的 import 区(在 `import com.sync.core.repository.ReplayStepRepository;` 下一行)加:

```java
import com.sync.core.repository.ReplayStepLogRepository;
```

在 mock 字段区,把这一行:

```java
    @Mock ReplayRoundRepository  roundRepo;
```

改为(在其后新增一行):

```java
    @Mock ReplayRoundRepository  roundRepo;
    @Mock ReplayStepLogRepository stepLogRepo;
```

把构造器调用:

```java
        service = new ReplayService(scriptRepo, stepRepo, runRepo, roundRepo, adb, ocr, screenshot,
                deviceService, stepLogService, imageTempStore, objectMapper);
```

改为:

```java
        service = new ReplayService(scriptRepo, stepRepo, runRepo, roundRepo, stepLogRepo, adb, ocr, screenshot,
                deviceService, stepLogService, imageTempStore, objectMapper);
```

- [ ] **Step 3: 对 TapRetryTest 做完全相同的三处改动**

在 `ReplayServiceTapRetryTest.java` 同样:加 `import com.sync.core.repository.ReplayStepLogRepository;`;在 `@Mock ReplayRoundRepository  roundRepo;` 后加 `@Mock ReplayStepLogRepository stepLogRepo;`;构造器调用在 `roundRepo,` 后插入 `stepLogRepo,`(改成上面 Step 2 的同款 12 参数形式)。

- [ ] **Step 4: 编译并跑这两个测试,确认绿**

Run: `cd /Users/mt/sync-platform && /opt/homebrew/bin/mvn -pl sync-api -am test -Dtest='ReplayServiceAssertTest,ReplayServiceTapRetryTest' 2>&1 | grep -iE "BUILD|Tests run"`
Expected: `BUILD SUCCESS`,`Tests run: N, Failures: 0, Errors: 0`。

- [ ] **Step 5: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/test/java/com/sync/api/service/ReplayServiceAssertTest.java sync-api/src/test/java/com/sync/api/service/ReplayServiceTapRetryTest.java && git commit -m "test: 修复 ReplayService 测试过时的构造器签名(补 stepLogRepo)"
```

---

### Task 2: 后端 — StepDto 加 id + `updateScript` 服务方法(TDD)

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`(给 `CreateScriptRequest.StepDto` 加 `id` 字段)
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`(新增 `updateScript`)
- Test: `sync-api/src/test/java/com/sync/api/service/ReplayServiceUpdateTest.java`(新建)

- [ ] **Step 1: 给 StepDto 加可空 id 字段**

在 `ReplayController.java` 的 `CreateScriptRequest.StepDto` 内,把:

```java
        @Data
        public static class StepDto {
            private String type;         // TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | INPUT_EVENT
            private String textTarget;
```

改为(在 `type` 前加 `id`):

```java
        @Data
        public static class StepDto {
            private Long   id;           // 编辑路径用于按 id 保留 imageTpl;创建路径忽略
            private String type;         // TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | INPUT_EVENT
            private String textTarget;
```

- [ ] **Step 2: 写失败测试 ReplayServiceUpdateTest**

新建 `sync-api/src/test/java/com/sync/api/service/ReplayServiceUpdateTest.java`:

```java
package com.sync.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.api.controller.ReplayController.CreateScriptRequest;
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ReplayStep;
import com.sync.core.repository.ReplayRoundRepository;
import com.sync.core.repository.ReplayRunRepository;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ReplayStepLogRepository;
import com.sync.core.repository.ReplayStepRepository;
import com.sync.core.service.DeviceService;
import com.sync.core.service.OcrProxyService;
import com.sync.core.service.ScreenshotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReplayServiceUpdateTest {

    @Mock ReplayScriptRepository  scriptRepo;
    @Mock ReplayStepRepository    stepRepo;
    @Mock ReplayRunRepository     runRepo;
    @Mock ReplayRoundRepository   roundRepo;
    @Mock ReplayStepLogRepository stepLogRepo;
    @Mock AdbCommandExecutor      adb;
    @Mock OcrProxyService         ocr;
    @Mock ScreenshotService       screenshot;
    @Mock DeviceService           deviceService;
    @Mock ReplayStepLogService    stepLogService;
    @Mock ImageTempStore          imageTempStore;

    ReplayService service;
    final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = new ReplayService(scriptRepo, stepRepo, runRepo, roundRepo, stepLogRepo, adb, ocr, screenshot,
                deviceService, stepLogService, imageTempStore, objectMapper);
        when(scriptRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private ReplayScript existingScript() {
        ReplayScript s = new ReplayScript();
        s.setId(1L);
        s.setName("旧名");
        s.setDeviceUdid("udidA");
        return s;
    }

    private ReplayStep existingStep(long id, int order, String type) {
        ReplayStep s = new ReplayStep();
        s.setId(id);
        s.setScriptId(1L);
        s.setStepOrder(order);
        s.setType(type);
        return s;
    }

    private CreateScriptRequest.StepDto dto(Long id, String type) {
        CreateScriptRequest.StepDto d = new CreateScriptRequest.StepDto();
        d.setId(id);
        d.setType(type);
        return d;
    }

    @Test
    void updateScript_preservesImageTplById() {
        ReplayStep img = existingStep(10L, 0, "TAP_IMAGE");
        img.setImageTpl("OLD_B64");
        when(scriptRepo.findById(1L)).thenReturn(Optional.of(existingScript()));
        when(stepRepo.findByScriptIdOrderByStepOrder(1L)).thenReturn(List.of(img));

        CreateScriptRequest req = new CreateScriptRequest();
        req.setName("旧名");
        req.setDeviceUdid("udidA");
        // 前端不回传 imageTpl(被查询 DTO 剔除),只带 id
        req.setSteps(List.of(dto(10L, "TAP_IMAGE")));

        service.updateScript(1L, req);

        ArgumentCaptor<ReplayStep> cap = ArgumentCaptor.forClass(ReplayStep.class);
        verify(stepRepo).save(cap.capture());
        assertEquals("OLD_B64", cap.getValue().getImageTpl());
    }

    @Test
    void updateScript_deletesOmittedStepsAndRenumbers() {
        when(scriptRepo.findById(1L)).thenReturn(Optional.of(existingScript()));
        when(stepRepo.findByScriptIdOrderByStepOrder(1L)).thenReturn(List.of(
                existingStep(10L, 0, "TAP_TEXT"),
                existingStep(11L, 1, "WAIT"),
                existingStep(12L, 2, "TAP_TEXT")));

        CreateScriptRequest req = new CreateScriptRequest();
        req.setName("旧名");
        req.setDeviceUdid("udidA");
        // 删掉中间那步,只保留 10 和 12
        req.setSteps(List.of(dto(10L, "TAP_TEXT"), dto(12L, "TAP_TEXT")));

        service.updateScript(1L, req);

        verify(stepRepo).deleteByScriptId(1L);
        ArgumentCaptor<ReplayStep> cap = ArgumentCaptor.forClass(ReplayStep.class);
        verify(stepRepo, times(2)).save(cap.capture());
        List<ReplayStep> saved = cap.getAllValues();
        assertEquals(0, saved.get(0).getStepOrder());
        assertEquals(1, saved.get(1).getStepOrder());
    }

    @Test
    void updateScript_editsFieldsAndName() {
        when(scriptRepo.findById(1L)).thenReturn(Optional.of(existingScript()));
        when(stepRepo.findByScriptIdOrderByStepOrder(1L)).thenReturn(List.of(existingStep(10L, 0, "TAP_TEXT")));

        CreateScriptRequest.StepDto edited = dto(10L, "TAP_TEXT");
        edited.setTextTarget("新目标");
        CreateScriptRequest req = new CreateScriptRequest();
        req.setName("新名");
        req.setDeviceUdid("udidA");
        req.setSteps(List.of(edited));

        ReplayScript result = service.updateScript(1L, req);

        assertEquals("新名", result.getName());
        ArgumentCaptor<ReplayStep> cap = ArgumentCaptor.forClass(ReplayStep.class);
        verify(stepRepo).save(cap.capture());
        assertEquals("新目标", cap.getValue().getTextTarget());
    }

    @Test
    void updateScript_throwsWhenScriptMissing() {
        when(scriptRepo.findById(99L)).thenReturn(Optional.empty());
        CreateScriptRequest req = new CreateScriptRequest();
        req.setSteps(List.of());
        assertThrows(NoSuchElementException.class, () -> service.updateScript(99L, req));
    }
}
```

- [ ] **Step 3: 跑测试确认失败**

Run: `cd /Users/mt/sync-platform && /opt/homebrew/bin/mvn -pl sync-api -am test -Dtest='ReplayServiceUpdateTest' 2>&1 | grep -iE "BUILD|cannot find symbol|updateScript"`
Expected: 编译失败,`cannot find symbol: method updateScript`。

- [ ] **Step 4: 实现 updateScript**

在 `ReplayService.java` 的 `listSteps` 方法(`// ── Replay execution` 注释之前)后面、紧接着插入:

```java
    public ReplayScript updateScript(Long id, CreateScriptRequest req) {
        ReplayScript script = scriptRepo.findById(id).orElseThrow();

        // 按 step id 保留旧 imageTpl(查询 DTO 剔除了该大字段,前端不会回传)
        java.util.Map<Long, String> imgById = new java.util.HashMap<>();
        for (ReplayStep s : stepRepo.findByScriptIdOrderByStepOrder(id)) {
            if (s.getImageTpl() != null) imgById.put(s.getId(), s.getImageTpl());
        }

        stepRepo.deleteByScriptId(id);

        int order = 0;
        for (CreateScriptRequest.StepDto dto : req.getSteps()) {
            ReplayStep step = new ReplayStep();
            step.setScriptId(id);
            step.setStepOrder(order++);
            step.setType(dto.getType());
            step.setTextTarget(dto.getTextTarget());
            String img = dto.getImageTpl();
            if ((img == null || img.isBlank()) && dto.getId() != null) {
                img = imgById.get(dto.getId());
            }
            step.setImageTpl(img);
            step.setHintX(dto.getHintX());
            step.setHintY(dto.getHintY());
            step.setX2(dto.getX2());
            step.setY2(dto.getY2());
            step.setDurationMs(dto.getDurationMs() > 0 ? dto.getDurationMs() : 300);
            step.setKeyCode(dto.getKeyCode());
            step.setInputText(dto.getInputText());
            if (dto.getAssertTexts() != null) {
                try {
                    step.setAssertTexts(objectMapper.writeValueAsString(dto.getAssertTexts()));
                } catch (Exception e) {
                    throw new IllegalArgumentException(
                            "Failed to serialize assertTexts: " + e.getMessage(), e);
                }
            }
            stepRepo.save(step);
        }
        if (req.getName() != null) script.setName(req.getName());
        script = scriptRepo.save(script);
        log.info("[Replay] Updated script id={} name='{}' steps={}", id, script.getName(), order);
        return script;
    }
```

加 `@org.springframework.transaction.annotation.Transactional` 注解到该方法上一行(或在方法签名前加 `@Transactional` 并补 import `org.springframework.transaction.annotation.Transactional`):

```java
    @org.springframework.transaction.annotation.Transactional
    public ReplayScript updateScript(Long id, CreateScriptRequest req) {
```

- [ ] **Step 5: 跑测试确认通过**

Run: `cd /Users/mt/sync-platform && /opt/homebrew/bin/mvn -pl sync-api -am test -Dtest='ReplayServiceUpdateTest' 2>&1 | grep -iE "BUILD|Tests run"`
Expected: `BUILD SUCCESS`,`Tests run: 4, Failures: 0, Errors: 0`。

- [ ] **Step 6: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/main/java/com/sync/api/controller/ReplayController.java sync-api/src/main/java/com/sync/api/service/ReplayService.java sync-api/src/test/java/com/sync/api/service/ReplayServiceUpdateTest.java && git commit -m "feat(api): ReplayService.updateScript 覆盖式更新脚本步骤,按 id 保留 imageTpl"
```

---

### Task 3: 后端 — PUT 接口

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`

- [ ] **Step 1: 加 PUT endpoint**

在 `ReplayController.java` 的 `createScript`(POST)方法后面插入:

```java
    /** Update a saved script: replace its name + full step list */
    @PutMapping("/scripts/{id}")
    public ResponseEntity<ReplayScript> updateScript(@PathVariable Long id,
                                                     @RequestBody CreateScriptRequest req) {
        try {
            return ResponseEntity.ok(replayService.updateScript(id, req));
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }
```

- [ ] **Step 2: 编译确认无误**

Run: `cd /Users/mt/sync-platform && /opt/homebrew/bin/mvn -pl sync-api -am compile 2>&1 | grep -iE "BUILD"`
Expected: `BUILD SUCCESS`。

- [ ] **Step 3: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/main/java/com/sync/api/controller/ReplayController.java && git commit -m "feat(api): 新增 PUT /api/replay/scripts/{id} 更新脚本接口"
```

---

### Task 4: 前端 — 类型与 API

**Files:**
- Modify: `sync-frontend/src/types/index.ts`
- Modify: `sync-frontend/src/api/replay.ts`

- [ ] **Step 1: 加更新请求类型**

在 `sync-frontend/src/types/index.ts` 的 `CreateScriptRequest` 接口(以 `}` 结束)之后插入:

```ts
/** PUT /replay/scripts/{id} 请求体:携带每步 id 用于后端保留 imageTpl */
export interface UpdateStepPayload {
  id?: number
  type: ReplayStepType
  textTarget?: string
  hintX: number
  hintY: number
  x2?: number
  y2?: number
  durationMs?: number
  keyCode?: number
  inputText?: string
  assertTexts?: string[]
}

export interface UpdateScriptRequest {
  name: string
  deviceUdid: string
  steps: UpdateStepPayload[]
}
```

- [ ] **Step 2: 加 updateScript API**

在 `sync-frontend/src/api/replay.ts` 顶部 import 行追加类型 `UpdateScriptRequest`(把现有 import 中 `CreateScriptRequest` 改为 `CreateScriptRequest, UpdateScriptRequest`),并在 `deleteScript` 定义之后插入:

```ts
export const updateScript = (id: number, req: UpdateScriptRequest): Promise<ReplayScript> =>
  http.put<ReplayScript>(`/replay/scripts/${id}`, req).then(r => r.data)
```

- [ ] **Step 3: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b 2>&1 | tail -5; echo "EXIT=$?"`
Expected: `EXIT=0`,无类型错误。

- [ ] **Step 4: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-frontend/src/types/index.ts sync-frontend/src/api/replay.ts && git commit -m "feat(web): 加 updateScript API 与 UpdateScriptRequest 类型"
```

---

### Task 5: 前端 — ReplayView 可编辑步骤弹窗

**Files:**
- Modify: `sync-frontend/src/views/ReplayView.vue`

说明:把"脚本步骤预览"只读弹窗改成可编辑表单。每步按类型渲染可编辑控件 + 删除按钮,底部"保存"。坐标只读展示。删到 0 步时禁止保存。

- [ ] **Step 1: 引入 updateScript 与类型**

把 `import { ... } from '../api/replay'` 块中的 `getScriptSteps,` 一行所在的 import,补上 `updateScript`(加到 `getScriptSteps,` 同一组里):

```ts
import {
  listScripts, deleteScript, startReplay, getScriptSteps, updateScript,
  listTasks, getTask, stopTask, getReport, deleteTask,
} from '../api/replay'
```

把 types import:

```ts
import type { ReplayScript, Device, ScriptStep, ReplayRun, ReplayRound, ReplayStepLog } from '../types'
```

改为:

```ts
import type { ReplayScript, Device, ScriptStep, ReplayRun, ReplayRound, ReplayStepLog, UpdateScriptRequest } from '../types'
```

- [ ] **Step 2: 加编辑态 state 与按键选项**

把:

```ts
const stepsPreviewVisible = ref(false)
const stepsPreviewLoading = ref(false)
const stepsPreviewSteps   = ref<ScriptStep[]>([])
```

改为:

```ts
const stepsPreviewVisible = ref(false)
const stepsPreviewLoading = ref(false)
const stepsPreviewSteps   = ref<ScriptStep[]>([])
const savingSteps         = ref(false)
const editScript          = ref<ReplayScript | null>(null)

interface EditStep {
  id: number
  type: ReplayStepType
  textTarget: string
  hintX: number
  hintY: number
  x2: number
  y2: number
  durationMs: number
  keyCode?: number
  inputText: string
  assertList: string[]
  assertDraft: string   // 当前正在输入的待添加断言文本
}
const editSteps = ref<EditStep[]>([])

const KEY_OPTIONS: { label: string; code: number }[] = [
  { label: '音量+', code: 24 }, { label: '音量-', code: 25 },
  { label: 'HOME', code: 3 }, { label: '返回', code: 4 }, { label: '菜单', code: 82 },
]
```

注意:`ReplayStepType` 需在 type import 中可用——把 import type 行里加上 `ReplayStepType`:

```ts
import type { ReplayScript, Device, ScriptStep, ReplayRun, ReplayRound, ReplayStepLog, UpdateScriptRequest, ReplayStepType } from '../types'
```

- [ ] **Step 3: 改 openStepsPreview 接收整行并构建编辑态**

把现有:

```ts
async function openStepsPreview(scriptId: number) {
  stepsPreviewVisible.value = true
  stepsPreviewLoading.value = true
  stepsPreviewSteps.value   = []
  try {
    stepsPreviewSteps.value = await getScriptSteps(scriptId)
  } catch {
    ElMessage.error('加载步骤失败')
    stepsPreviewVisible.value = false
  } finally {
    stepsPreviewLoading.value = false
  }
}
```

替换为:

```ts
async function openStepsPreview(row: ReplayScript) {
  editScript.value = row
  stepsPreviewVisible.value = true
  stepsPreviewLoading.value = true
  editSteps.value = []
  try {
    const steps = await getScriptSteps(row.id)
    editSteps.value = steps.map(toEditStep)
  } catch {
    ElMessage.error('加载步骤失败')
    stepsPreviewVisible.value = false
  } finally {
    stepsPreviewLoading.value = false
  }
}

function toEditStep(s: ScriptStep): EditStep {
  let assertList: string[] = []
  if (s.assertTexts) {
    try { assertList = JSON.parse(s.assertTexts) } catch { assertList = [] }
  }
  return {
    id: s.id,
    type: s.type,
    textTarget: s.textTarget ?? '',
    hintX: s.hintX, hintY: s.hintY, x2: s.x2, y2: s.y2,
    durationMs: s.durationMs ?? 300,
    keyCode: s.keyCode,
    inputText: s.inputText ?? '',
    assertList,
    assertDraft: '',
  }
}

function removeEditStep(i: number) {
  editSteps.value.splice(i, 1)
}

function addAssertText(step: EditStep) {
  const t = step.assertDraft.trim()
  if (!t) return
  step.assertList.push(t)
  step.assertDraft = ''
}

function removeAssertText(step: EditStep, idx: number) {
  step.assertList.splice(idx, 1)
}

async function handleSaveEdit() {
  if (!editScript.value) return
  if (editSteps.value.length === 0) {
    ElMessage.warning('至少保留一步')
    return
  }
  const req: UpdateScriptRequest = {
    name: editScript.value.name,
    deviceUdid: editScript.value.deviceUdid,
    steps: editSteps.value.map(s => ({
      id: s.id,
      type: s.type,
      textTarget: s.type === 'TAP_TEXT' ? s.textTarget : undefined,
      hintX: s.hintX, hintY: s.hintY, x2: s.x2, y2: s.y2,
      durationMs: s.durationMs,
      keyCode: s.type === 'KEY_EVENT' ? s.keyCode : undefined,
      inputText: s.type === 'INPUT_EVENT' ? s.inputText : undefined,
      assertTexts: s.type === 'ASSERT' ? s.assertList : undefined,
    })),
  }
  savingSteps.value = true
  try {
    await updateScript(editScript.value.id, req)
    ElMessage.success('已保存')
    // 重新拉取以反映删除/重排后的结果
    const steps = await getScriptSteps(editScript.value.id)
    editSteps.value = steps.map(toEditStep)
  } catch {
    ElMessage.error('保存失败')
  } finally {
    savingSteps.value = false
  }
}
```

- [ ] **Step 4: 改"查看步骤"按钮传整行**

把表格里:

```html
              <el-button
                size="small" text type="primary"
                @click="openStepsPreview(row.id)"
              >查看步骤</el-button>
```

改为:

```html
              <el-button
                size="small" text type="primary"
                @click="openStepsPreview(row)"
              >编辑步骤</el-button>
```

- [ ] **Step 5: 替换弹窗模板为可编辑表单**

把整个步骤预览弹窗(从 `<!-- ── Steps preview dialog` 注释下的 `<el-dialog v-model="stepsPreviewVisible"` 到对应 `</el-dialog>`)替换为:

```html
    <!-- ── Steps edit dialog ─────────────────────────────────────── -->
    <el-dialog
      v-model="stepsPreviewVisible"
      title="编辑脚本步骤"
      width="min(92vw, 560px)"
      :show-close="true"
      @closed="editSteps = []; editScript = null"
    >
      <div class="preview-body">
        <el-icon v-if="stepsPreviewLoading" class="preview-loading"><Loading /></el-icon>
        <div v-else-if="editSteps.length === 0" class="empty-hint">暂无步骤(至少保留一步,否则无法保存)</div>
        <div v-else class="edit-list">
          <div v-for="(step, i) in editSteps" :key="step.id" class="edit-row">
            <div class="edit-row-header">
              <span class="timeline-seq">#{{ i + 1 }}</span>
              <span class="timeline-action">{{ mapActionType(step.type) }}</span>
              <el-button size="small" text type="danger" @click="removeEditStep(i)">删除</el-button>
            </div>
            <div class="edit-row-body">
              <!-- TAP_TEXT: 编辑 OCR 目标文本 -->
              <el-input
                v-if="step.type === 'TAP_TEXT'"
                v-model="step.textTarget" size="small" placeholder="OCR 目标文本"
              />
              <!-- TAP_IMAGE: 不可编辑 -->
              <span v-else-if="step.type === 'TAP_IMAGE'" class="edit-readonly">
                图片点击 ({{ pct(step.hintX) }}, {{ pct(step.hintY) }}) — 参数不可编辑
              </span>
              <!-- SWIPE / LONG_PRESS: 编辑时长 -->
              <div v-else-if="step.type === 'SWIPE' || step.type === 'LONG_PRESS'" class="edit-inline">
                <span class="edit-readonly">
                  <template v-if="step.type === 'SWIPE' && (step.x2 !== step.hintX || step.y2 !== step.hintY)">
                    滑动 ({{ pct(step.hintX) }},{{ pct(step.hintY) }}) → ({{ pct(step.x2) }},{{ pct(step.y2) }})
                  </template>
                  <template v-else>坐标 ({{ pct(step.hintX) }}, {{ pct(step.hintY) }})</template>
                </span>
                <el-input-number v-model="step.durationMs" :min="50" :max="10000" :step="50" size="small" />
                <span class="edit-unit">ms</span>
              </div>
              <!-- WAIT: 编辑等待秒数 -->
              <div v-else-if="step.type === 'WAIT'" class="edit-inline">
                <span class="edit-unit">等待</span>
                <el-input-number
                  :model-value="step.durationMs / 1000"
                  @update:model-value="v => step.durationMs = Math.round((v || 0) * 1000)"
                  :min="0.1" :max="60" :step="0.1" :precision="1" size="small"
                />
                <span class="edit-unit">秒</span>
              </div>
              <!-- KEY_EVENT: 下拉选 5 键 -->
              <el-select v-else-if="step.type === 'KEY_EVENT'" v-model="step.keyCode" size="small" placeholder="选择按键">
                <el-option v-for="k in KEY_OPTIONS" :key="k.code" :label="k.label" :value="k.code" />
              </el-select>
              <!-- INPUT_EVENT: 编辑输入文本 -->
              <el-input
                v-else-if="step.type === 'INPUT_EVENT'"
                v-model="step.inputText" size="small" placeholder="输入文本(仅英文/数字/符号)"
              />
              <!-- ASSERT: 断言文本标签增删 -->
              <div v-else-if="step.type === 'ASSERT'" class="edit-assert">
                <el-tag
                  v-for="(t, ti) in step.assertList" :key="ti"
                  closable size="small" @close="removeAssertText(step, ti)"
                  style="margin: 0 6px 6px 0"
                >{{ t }}</el-tag>
                <el-input
                  v-model="step.assertDraft" size="small" style="width: 160px"
                  placeholder="加断言文本回车" @keyup.enter="addAssertText(step)"
                />
              </div>
              <span v-else class="edit-readonly">{{ step.type }}</span>
            </div>
          </div>
        </div>
      </div>
      <template #footer>
        <el-button @click="stepsPreviewVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="savingSteps"
          :disabled="editSteps.length === 0"
          @click="handleSaveEdit"
        >保存</el-button>
      </template>
    </el-dialog>
```

- [ ] **Step 6: 加样式**

在 `<style scoped>` 区末尾(最后一个 `}` 之后、`</style>` 之前)追加:

```css
.edit-list { display: flex; flex-direction: column; gap: 12px; }
.edit-row { border: 1px solid #2a2a3a; border-radius: 8px; padding: 10px 12px; }
.edit-row-header { display: flex; align-items: center; gap: 10px; margin-bottom: 8px; }
.edit-row-body { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.edit-inline { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.edit-unit { color: #94a3b8; font-size: 12px; }
.edit-readonly { color: #94a3b8; font-size: 13px; }
.edit-assert { display: flex; align-items: center; flex-wrap: wrap; }
```

- [ ] **Step 7: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc -b 2>&1 | tail -8; echo "EXIT=$?"`
Expected: `EXIT=0`。若报 `describeStep` 未使用,删除 `describeStep` 函数(它原仅服务于只读 timeline)。

- [ ] **Step 8: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-frontend/src/views/ReplayView.vue && git commit -m "feat(web): ReplayView 步骤弹窗改为可编辑(改参数+删步),坐标只读"
```

---

### Task 6: 集成验证(编译 + 重启 + 浏览器手测)

**Files:** 无(验证)

- [ ] **Step 1: 全量后端测试**

Run: `cd /Users/mt/sync-platform && /opt/homebrew/bin/mvn -pl sync-api -am test 2>&1 | grep -iE "BUILD|Tests run:" | tail -10`
Expected: `BUILD SUCCESS`,所有测试 0 失败 0 错误。

- [ ] **Step 2: 重启 sync-api**

按本项目既有方式重启(`mvn -pl sync-api spring-boot:run`,用 .m2 的 sync-core JAR)。确认启动无异常、端口正常监听。

- [ ] **Step 3: 接口冒烟**

Run(替换 `<id>` 为一个存在的脚本 id;先 `GET /api/replay/scripts` 取一个):
```bash
curl -s -X PUT http://localhost:8080/api/replay/scripts/<id> \
  -H 'Content-Type: application/json' \
  -d '{"name":"冒烟","deviceUdid":"x","steps":[{"id":1,"type":"WAIT","hintX":0,"hintY":0,"x2":0,"y2":0,"durationMs":1500}]}' -w '\nHTTP %{http_code}\n'
```
Expected:对存在的脚本返回 200 + 脚本 JSON;对不存在的 id 返回 404。(注意:此调用会真改该脚本,选一个可丢弃的测试脚本,或先记下原步骤。)

- [ ] **Step 4: 浏览器手测(golden path + 边界)**

启动前端 `npm run dev`,在回放脚本页:
1. 点某脚本"编辑步骤"→ 弹窗列出各步,按类型显示对应可编辑控件。
2. 改 TAP_TEXT 文本、改 WAIT 秒数、改 KEY_EVENT 下拉、INPUT_EVENT 文本、ASSERT 增删标签 → 保存 → 提示"已保存" → 重新打开确认持久化。
3. 删除某步 → 保存 → 重新打开确认该步消失、序号连续。
4. 删到只剩 0 步 → "保存"按钮禁用 / 或提示"至少保留一步"。
5. 含 TAP_IMAGE 的脚本:删别的步保存后,回放该脚本确认 TAP_IMAGE 仍能匹配(imageTpl 未丢)。

报告:能在浏览器实测则逐条记录结果;不能实测则明确说明哪些只过了类型检查/接口冒烟、哪些需人工验证。

---

## 自检

- **Spec 覆盖**:可编辑矩阵(Task5 模板逐类型覆盖 TAP_TEXT/TAP_IMAGE/SWIPE/LONG_PRESS/WAIT/KEY_EVENT/INPUT_EVENT/ASSERT)✓;删除单步(removeEditStep + 后端覆盖)✓;PUT 覆盖式 + imageTpl 保留(Task2/3 + 测试)✓;坐标只读(模板里坐标只展示不绑定输入)✓;删到 0 步禁止保存(按钮 disabled + handleSaveEdit 守卫)✓;404(Task3 catch)✓;INPUT_EVENT 提示仅英文/数字/符号 ✓。
- **占位符**:无 TBD/TODO;每个改代码的步骤都给了完整代码。
- **类型一致**:`updateScript(id, req)`、`UpdateScriptRequest`、`EditStep`、`KEY_OPTIONS`、`toEditStep/removeEditStep/addAssertText/removeAssertText/handleSaveEdit` 命名在前后端各任务间一致;后端 12 参数构造器在 Task1/Task2 测试中一致。
- **额外发现**:Task1 修复的两个过时测试是 spec 未提及但实现必需的前置(否则模块测试跑不起来),已纳入计划。

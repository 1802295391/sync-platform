# Group Control Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Enable multi-device group control — user operates on a master device's live scrcpy canvas and all gestures (tap, swipe, long press, keyboard) are broadcast to all slave devices via Sonic Agent.

**Architecture:** Frontend captures gestures on `MasterScreen.vue` (scrcpy stream + mouse event state machine), emits `GestureEvent` → `ConsoleView` calls `useSyncWs.send(ActionMessage)` → `/ws/sync` → `DirectDispatchService.dispatch()` → `CommandPusher` fans out to master + all slaves via Sonic Agent WebSocket. Backend changes are minimal: add master to the dispatch loop, add a `POST /api/sessions/{id}/slaves` endpoint for dynamic slave addition.

**Tech Stack:** Vue 3 + TypeScript + Element Plus (frontend); Spring Boot + Mockito (backend tests); existing `useScrcpy`, `useSyncWs`, `CommandPusher` reused unchanged.

---

## File Map

| Action | Path | Responsibility |
|---|---|---|
| Modify | `sync-core/src/main/java/com/sync/core/service/SessionService.java` | Add `addSlaves()` |
| Modify | `sync-core/src/test/java/com/sync/core/service/SessionServiceTest.java` | Test `addSlaves()` |
| Modify | `sync-api/src/main/java/com/sync/api/service/DirectDispatchService.java` | Dispatch to master too |
| Create | `sync-api/src/test/java/com/sync/api/service/DirectDispatchServiceTest.java` | Test master dispatch |
| Modify | `sync-api/src/main/java/com/sync/api/controller/SessionController.java` | Add POST /{id}/slaves |
| Modify | `sync-frontend/src/api/sessions.ts` | Add `addSessionSlaves()` |
| Create | `sync-frontend/src/composables/useGesture.ts` | Mouse → TAP/SWIPE/LONG_PRESS |
| Create | `sync-frontend/src/components/MasterScreen.vue` | Left panel: stream + gesture |
| Create | `sync-frontend/src/components/SlaveScreen.vue` | Right panel: stream only |
| Create | `sync-frontend/src/components/AddSlaveDialog.vue` | Dynamic slave addition |
| Modify | `sync-frontend/src/views/ConsoleView.vue` | Left-master / right-slave layout |

---

## Task 1: SessionService — add `addSlaves()`

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/service/SessionService.java`
- Modify: `sync-core/src/test/java/com/sync/core/service/SessionServiceTest.java`

- [ ] **Step 1: Write the failing test**

Add to `SessionServiceTest.java` (after the existing test method):

```java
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
```

- [ ] **Step 2: Run tests to confirm they fail**

```bash
mvn test -pl sync-core -Dtest=SessionServiceTest -q
```

Expected: `addSlaves_savesNewEntitiesAndUpdatesRedis` → FAIL (method not found)

- [ ] **Step 3: Implement `addSlaves()` in `SessionService.java`**

Add this method after `closeSession()`:

```java
@Transactional
public void addSlaves(Long sessionId, List<Long> deviceIds) {
    List<Long> toAdd = deviceIds.stream()
        .filter(deviceId -> {
            SessionSlave.SessionSlaveId id = new SessionSlave.SessionSlaveId();
            id.setSessionId(sessionId);
            id.setDeviceId(deviceId);
            return !slaveRepository.existsById(id);
        })
        .toList();

    for (Long deviceId : toAdd) {
        SessionSlave slave = new SessionSlave();
        SessionSlave.SessionSlaveId id = new SessionSlave.SessionSlaveId();
        id.setSessionId(sessionId);
        id.setDeviceId(deviceId);
        slave.setId(id);
        slaveRepository.save(slave);
    }

    if (!toAdd.isEmpty()) {
        String key = String.format(SESSION_DEVICES_KEY, sessionId);
        String[] values = toAdd.stream().map(String::valueOf).toArray(String[]::new);
        redisTemplate.opsForSet().add(key, values);
        log.info("Added slaves {} to session {}", toAdd, sessionId);
    }
}
```

- [ ] **Step 4: Run tests to confirm they pass**

```bash
mvn test -pl sync-core -Dtest=SessionServiceTest -q
```

Expected: all 3 tests PASS

- [ ] **Step 5: Commit**

```bash
git add sync-core/src/main/java/com/sync/core/service/SessionService.java \
        sync-core/src/test/java/com/sync/core/service/SessionServiceTest.java
git commit -m "feat(core): add SessionService.addSlaves() with duplicate guard"
```

---

## Task 2: DirectDispatchService — dispatch to master too

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/DirectDispatchService.java`
- Create: `sync-api/src/test/java/com/sync/api/service/DirectDispatchServiceTest.java`

- [ ] **Step 1: Create the test file**

Create `sync-api/src/test/java/com/sync/api/service/DirectDispatchServiceTest.java`:

```java
package com.sync.api.service;

import com.sync.common.protocol.ActionMessage;
import com.sync.common.protocol.ActionType;
import com.sync.core.entity.Device;
import com.sync.core.entity.SyncSession;
import com.sync.core.service.DeviceService;
import com.sync.core.service.SessionService;
import com.sync.gateway.CommandPusher;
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
    @Mock CommandPusher commandPusher;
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
        when(commandPusher.push(any(), any(), any(), anyInt(), anyInt(), anyInt())).thenReturn(true);

        ActionMessage action = new ActionMessage();
        action.setType(ActionType.TAP);
        action.setX(0.5); action.setY(0.5);

        service.dispatch(10L, action);

        verify(commandPusher, times(3)).push(anyString(), anyString(), eq(action), anyInt(), anyInt(), anyInt());
    }

    @Test
    void dispatch_doesNothingWhenSessionNotFound() {
        when(sessionService.findById(99L)).thenReturn(Optional.empty());

        service.dispatch(99L, new ActionMessage());

        verifyNoInteractions(commandPusher);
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
```

- [ ] **Step 2: Run tests to confirm they fail**

```bash
mvn test -pl sync-api -Dtest=DirectDispatchServiceTest -q
```

Expected: `dispatch_sendsToMasterAndAllSlaves` → FAIL (currently dispatches to 2 slaves only, not 3)

- [ ] **Step 3: Update `DirectDispatchService.dispatch()` to include master**

Replace the entire `dispatch()` method:

```java
public void dispatch(Long sessionId, ActionMessage action) {
    SyncSession session = sessionService.findById(sessionId).orElse(null);
    if (session == null) {
        log.warn("Session {} not found, dropping action", sessionId);
        return;
    }

    List<Long> deviceIds = new ArrayList<>(sessionService.getSlaveDeviceIds(sessionId));
    deviceIds.add(session.getMasterDeviceId());

    for (Long deviceId : deviceIds) {
        deviceService.findById(deviceId).ifPresent(device -> push(device, action));
    }
}
```

Also add to the imports at the top of the file:

```java
import com.sync.core.entity.SyncSession;
import java.util.ArrayList;
```

- [ ] **Step 4: Run tests to confirm they pass**

```bash
mvn test -pl sync-api -Dtest=DirectDispatchServiceTest -q
```

Expected: both tests PASS

- [ ] **Step 5: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/service/DirectDispatchService.java \
        sync-api/src/test/java/com/sync/api/service/DirectDispatchServiceTest.java
git commit -m "feat(api): dispatch action to master device as well as slaves"
```

---

## Task 3: SessionController — `POST /api/sessions/{id}/slaves`

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/SessionController.java`

- [ ] **Step 1: Add the endpoint and request class to `SessionController.java`**

Add after the existing `close()` method:

```java
@PostMapping("/{id}/slaves")
public ResponseEntity<Void> addSlaves(@PathVariable Long id,
                                       @RequestBody AddSlavesRequest req) {
    sessionService.addSlaves(id, req.getDeviceIds());
    return ResponseEntity.ok().build();
}

@Data
public static class AddSlavesRequest {
    private List<Long> deviceIds;
}
```

- [ ] **Step 2: Build to verify compilation**

```bash
mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q
```

Expected: BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/controller/SessionController.java
git commit -m "feat(api): add POST /api/sessions/{id}/slaves endpoint"
```

---

## Task 4: Frontend API — `addSessionSlaves()`

**Files:**
- Modify: `sync-frontend/src/api/sessions.ts`

- [ ] **Step 1: Add the API call to `sessions.ts`**

Append to the file:

```typescript
export const addSessionSlaves = (id: number, deviceIds: number[]): Promise<void> =>
  http.post(`/sessions/${id}/slaves`, { deviceIds }).then(() => undefined)
```

- [ ] **Step 2: Commit**

```bash
git add sync-frontend/src/api/sessions.ts
git commit -m "feat(frontend): add addSessionSlaves API call"
```

---

## Task 5: `useGesture.ts` — mouse-to-gesture state machine

**Files:**
- Create: `sync-frontend/src/composables/useGesture.ts`

- [ ] **Step 1: Create `useGesture.ts`**

```typescript
import { onMounted, onUnmounted, type Ref } from 'vue'
import type { ActionMessage } from '../types'

export type GestureEvent = Omit<ActionMessage, 'sessionId' | 'ts'>

const LONG_PRESS_MS = 500
const SWIPE_THRESHOLD_PX = 10

export function useGesture(
  canvasRef: Ref<HTMLCanvasElement | undefined>,
  onGesture: (event: GestureEvent) => void
) {
  let startX = 0
  let startY = 0
  let startTime = 0
  let isSwipe = false
  let longPressTriggered = false
  let longPressTimer: ReturnType<typeof setTimeout> | null = null

  function relative(clientX: number, clientY: number, el: HTMLElement) {
    const r = el.getBoundingClientRect()
    return { x: (clientX - r.left) / r.width, y: (clientY - r.top) / r.height }
  }

  function onDown(clientX: number, clientY: number) {
    const el = canvasRef.value
    if (!el) return
    const pos = relative(clientX, clientY, el)
    startX = pos.x; startY = pos.y; startTime = Date.now()
    isSwipe = false; longPressTriggered = false
    longPressTimer = setTimeout(() => {
      longPressTriggered = true
      onGesture({ type: 'LONG_PRESS', x: startX, y: startY, duration: LONG_PRESS_MS })
    }, LONG_PRESS_MS)
  }

  function onMove(clientX: number, clientY: number) {
    const el = canvasRef.value
    if (!el || !startTime) return
    const r = el.getBoundingClientRect()
    const dx = Math.abs(clientX - r.left - startX * r.width)
    const dy = Math.abs(clientY - r.top - startY * r.height)
    if (dx > SWIPE_THRESHOLD_PX || dy > SWIPE_THRESHOLD_PX) {
      isSwipe = true
      if (longPressTimer) { clearTimeout(longPressTimer); longPressTimer = null }
    }
  }

  function onUp(clientX: number, clientY: number) {
    if (longPressTimer) { clearTimeout(longPressTimer); longPressTimer = null }
    const el = canvasRef.value
    if (!el || !startTime || longPressTriggered) { startTime = 0; return }
    const pos = relative(clientX, clientY, el)
    const duration = Date.now() - startTime
    startTime = 0
    if (isSwipe) {
      onGesture({ type: 'SWIPE', x: startX, y: startY, x2: pos.x, y2: pos.y, duration })
    } else {
      onGesture({ type: 'TAP', x: startX, y: startY })
    }
  }

  const mousedown = (e: MouseEvent) => onDown(e.clientX, e.clientY)
  const mousemove = (e: MouseEvent) => onMove(e.clientX, e.clientY)
  const mouseup   = (e: MouseEvent) => onUp(e.clientX, e.clientY)

  onMounted(() => {
    const el = canvasRef.value
    if (!el) return
    el.addEventListener('mousedown', mousedown)
    el.addEventListener('mousemove', mousemove)
    el.addEventListener('mouseup', mouseup)
  })

  onUnmounted(() => {
    const el = canvasRef.value
    if (el) {
      el.removeEventListener('mousedown', mousedown)
      el.removeEventListener('mousemove', mousemove)
      el.removeEventListener('mouseup', mouseup)
    }
    if (longPressTimer) clearTimeout(longPressTimer)
  })
}
```

- [ ] **Step 2: Commit**

```bash
git add sync-frontend/src/composables/useGesture.ts
git commit -m "feat(frontend): add useGesture composable (TAP/SWIPE/LONG_PRESS)"
```

---

## Task 6: `MasterScreen.vue` — left panel with live stream + gesture capture

**Files:**
- Create: `sync-frontend/src/components/MasterScreen.vue`

- [ ] **Step 1: Create `MasterScreen.vue`**

```vue
<template>
  <div class="master-screen">
    <div class="screen-label">
      <span class="master-tag">MASTER</span>
      <span v-if="device">{{ device.brand }} {{ device.model }}</span>
      <span class="status-dot" :class="scrcpyStatus" />
    </div>
    <div class="canvas-wrap">
      <canvas ref="canvasRef" class="stream-canvas" />
      <div v-if="scrcpyStatus !== 'streaming'" class="overlay">
        <span v-if="scrcpyStatus === 'connecting'">连接中…</span>
        <span v-else-if="scrcpyStatus === 'error'" class="err">{{ errorMsg || '连接失败' }}</span>
        <span v-else>等待画面…</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import type { Device } from '../types'
import { useScrcpy } from '../composables/useScrcpy'
import { useGesture, type GestureEvent } from '../composables/useGesture'

const props = defineProps<{
  udid: string
  device?: Device
}>()

const emit = defineEmits<{ gesture: [event: GestureEvent] }>()

const canvasRef = ref<HTMLCanvasElement>()
const { connect, status: scrcpyStatus, errorMsg } = useScrcpy()

useGesture(canvasRef, (event) => emit('gesture', event))

onMounted(() => {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  connect(`${proto}://${location.host}/ws/scrcpy/${props.udid}`, canvasRef.value!)
})
</script>

<style scoped>
.master-screen {
  display: flex;
  flex-direction: column;
  height: 100%;
}
.screen-label {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  font-size: 12px;
  color: #94a3b8;
  flex-shrink: 0;
}
.master-tag {
  color: #e94560;
  font-weight: bold;
  font-size: 11px;
}
.status-dot {
  width: 7px; height: 7px; border-radius: 50%; margin-left: auto;
}
.status-dot.streaming { background: #4ade80; }
.status-dot.connecting { background: #facc15; }
.status-dot.error { background: #ef4444; }
.status-dot.idle { background: #475569; }
.canvas-wrap {
  flex: 1;
  position: relative;
  background: #000;
  cursor: crosshair;
  border-radius: 4px;
  overflow: hidden;
}
.stream-canvas {
  width: 100%;
  height: 100%;
  display: block;
  object-fit: contain;
}
.overlay {
  position: absolute; inset: 0;
  display: flex; align-items: center; justify-content: center;
  background: rgba(0,0,0,0.65);
  font-size: 14px; color: #94a3b8;
}
.overlay .err { color: #f87171; }
</style>
```

- [ ] **Step 2: Commit**

```bash
git add sync-frontend/src/components/MasterScreen.vue
git commit -m "feat(frontend): add MasterScreen component (scrcpy stream + gesture capture)"
```

---

## Task 7: `SlaveScreen.vue` — right panel stream-only tile

**Files:**
- Create: `sync-frontend/src/components/SlaveScreen.vue`

- [ ] **Step 1: Create `SlaveScreen.vue`**

```vue
<template>
  <div class="slave-screen">
    <div class="screen-label">
      <span>{{ device?.brand }} {{ device?.model }}</span>
      <span class="dot" :class="onlineStatus" />
      <button class="remove-btn" @click="emit('remove', udid)" title="移除">×</button>
    </div>
    <div class="canvas-wrap">
      <canvas ref="canvasRef" class="stream-canvas" />
      <div v-if="scrcpyStatus !== 'streaming'" class="overlay">
        <span v-if="onlineStatus === 'offline'" class="err">设备离线</span>
        <span v-else-if="scrcpyStatus === 'connecting'">连接中…</span>
        <span v-else-if="scrcpyStatus === 'error'" class="err">连接失败</span>
        <span v-else>等待画面…</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import type { Device } from '../types'
import { useScrcpy } from '../composables/useScrcpy'

const props = defineProps<{
  udid: string
  device?: Device
  onlineStatus: 'online' | 'offline'
}>()

const emit = defineEmits<{ remove: [udid: string] }>()

const canvasRef = ref<HTMLCanvasElement>()
const { connect, status: scrcpyStatus } = useScrcpy()

onMounted(() => {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  connect(`${proto}://${location.host}/ws/scrcpy/${props.udid}`, canvasRef.value!)
})
</script>

<style scoped>
.slave-screen {
  display: flex;
  flex-direction: column;
  width: 220px;
  flex-shrink: 0;
  border: 1px solid #1e293b;
  border-radius: 8px;
  overflow: hidden;
  background: #0f172a;
}
.screen-label {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  font-size: 11px;
  color: #94a3b8;
  flex-shrink: 0;
}
.dot { width: 7px; height: 7px; border-radius: 50%; }
.dot.online { background: #4ade80; }
.dot.offline { background: #ef4444; }
.remove-btn {
  margin-left: auto;
  background: none; border: none; color: #475569;
  cursor: pointer; font-size: 14px; line-height: 1;
  padding: 0 2px;
}
.remove-btn:hover { color: #f87171; }
.canvas-wrap {
  flex: 1;
  min-height: 140px;
  position: relative;
  background: #000;
}
.stream-canvas { width: 100%; height: 100%; display: block; }
.overlay {
  position: absolute; inset: 0;
  display: flex; align-items: center; justify-content: center;
  background: rgba(0,0,0,0.65);
  font-size: 12px; color: #94a3b8;
}
.overlay .err { color: #f87171; }
</style>
```

- [ ] **Step 2: Commit**

```bash
git add sync-frontend/src/components/SlaveScreen.vue
git commit -m "feat(frontend): add SlaveScreen component (scrcpy stream, no gesture capture)"
```

---

## Task 8: `AddSlaveDialog.vue` — dynamically add slaves to a session

**Files:**
- Create: `sync-frontend/src/components/AddSlaveDialog.vue`

- [ ] **Step 1: Create `AddSlaveDialog.vue`**

```vue
<template>
  <el-dialog v-model="visible" title="添加从设备" width="480px">
    <div v-if="availableDevices.length === 0" style="color:#64748b;text-align:center;padding:16px;">
      没有可用的在线设备
    </div>
    <el-checkbox-group v-else v-model="selectedIds">
      <div v-for="d in availableDevices" :key="d.id" class="device-row">
        <el-checkbox :value="d.id">
          {{ d.brand }} {{ d.model }}
          <span class="udid">{{ d.udid }}</span>
        </el-checkbox>
      </div>
    </el-checkbox-group>
    <template #footer>
      <el-button @click="cancel">取消</el-button>
      <el-button
        type="primary"
        :disabled="selectedIds.length === 0"
        :loading="loading"
        @click="confirm"
      >
        确认添加
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { useDeviceStore } from '../stores/useDeviceStore'
import { addSessionSlaves } from '../api/sessions'

const props = defineProps<{
  sessionId: number
  existingUdids: string[]
}>()

const emit = defineEmits<{ added: [udids: string[]] }>()
const visible = defineModel<boolean>({ default: false })

const deviceStore = useDeviceStore()
const selectedIds = ref<number[]>([])
const loading = ref(false)

const availableDevices = computed(() =>
  deviceStore.devices.filter(
    d => d.status === 'online' && !props.existingUdids.includes(d.udid)
  )
)

function cancel() {
  visible.value = false
  selectedIds.value = []
}

async function confirm() {
  loading.value = true
  try {
    await addSessionSlaves(props.sessionId, selectedIds.value)
    const added = selectedIds.value
      .map(id => deviceStore.devices.find(d => d.id === id)?.udid)
      .filter((u): u is string => !!u)
    emit('added', added)
    visible.value = false
    selectedIds.value = []
  } catch {
    ElMessage.error('添加从设备失败')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.device-row { padding: 6px 0; }
.udid { margin-left: 8px; font-size: 11px; color: #64748b; }
</style>
```

- [ ] **Step 2: Commit**

```bash
git add sync-frontend/src/components/AddSlaveDialog.vue
git commit -m "feat(frontend): add AddSlaveDialog for dynamic slave addition"
```

---

## Task 9: `ConsoleView.vue` — left-master / right-slave layout

**Files:**
- Modify: `sync-frontend/src/views/ConsoleView.vue`

- [ ] **Step 1: Rewrite `ConsoleView.vue`**

Replace the entire file content:

```vue
<template>
  <div class="console-view">
    <!-- 降级提示 -->
    <el-result
      v-if="!syncStore.currentSession"
      icon="warning"
      title="会话数据不存在"
      sub-title="请从会话列表页重新进入"
    >
      <template #extra>
        <el-button type="primary" @click="router.push('/sessions')">返回会话列表</el-button>
      </template>
    </el-result>

    <template v-else>
      <!-- 顶部状态栏 -->
      <div class="status-bar">
        <span class="session-name">{{ syncStore.currentSession.name }}</span>
        <el-tag :type="wsTagType" size="small">{{ wsStatusLabel }}</el-tag>
        <span class="device-count">{{ 1 + slaveUdids.length }} 台设备</span>
        <el-button type="danger" size="small" style="margin-left:auto" @click="handleCloseSession">
          关闭会话
        </el-button>
      </div>

      <!-- 主体：左侧主控 + 右侧从机 -->
      <div class="main-area">
        <div class="master-panel">
          <MasterScreen
            :udid="masterUdid"
            :device="masterDevice"
            @gesture="sendAction"
          />
        </div>

        <div class="slave-panel">
          <SlaveScreen
            v-for="udid in slaveUdids"
            :key="udid"
            :udid="udid"
            :device="deviceByUdid(udid)"
            :online-status="statusByUdid(udid)"
            @remove="removeSlave"
          />
          <button class="add-btn" @click="showAddDialog = true">+ 添加设备</button>
        </div>
      </div>

      <!-- 底部工具栏 -->
      <div class="bottom-toolbar">
        <el-input
          v-model="inputText"
          placeholder="输入文字发送..."
          style="flex:1"
          @keyup.enter="sendText"
          clearable
        />
        <el-button type="primary" @click="sendText">发送</el-button>
        <el-button @click="sendKey(4)">返回</el-button>
        <el-button @click="sendKey(3)">Home</el-button>
      </div>
    </template>

    <AddSlaveDialog
      v-model="showAddDialog"
      :session-id="Number(sessionId)"
      :existing-udids="[masterUdid, ...slaveUdids]"
      @added="onSlavesAdded"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useDeviceStore } from '../stores/useDeviceStore'
import { useSessionStore } from '../stores/useSessionStore'
import { useSyncStore } from '../stores/useSyncStore'
import { useSyncWs } from '../composables/useSyncWs'
import MasterScreen from '../components/MasterScreen.vue'
import SlaveScreen from '../components/SlaveScreen.vue'
import AddSlaveDialog from '../components/AddSlaveDialog.vue'
import type { GestureEvent } from '../composables/useGesture'

const route = useRoute()
const router = useRouter()
const deviceStore = useDeviceStore()
const sessionStore = useSessionStore()
const syncStore = useSyncStore()
const { connect, disconnect, send, status: wsStatus } = useSyncWs()

const sessionId = route.params.sessionId as string
const inputText = ref('')
const showAddDialog = ref(false)
const slaveUdids = ref<string[]>([])

const masterUdid = computed(() => {
  const session = syncStore.currentSession
  if (!session) return ''
  return deviceStore.devices.find(d => d.id === session.masterDeviceId)?.udid ?? ''
})

const masterDevice = computed(() =>
  deviceStore.devices.find(d => d.udid === masterUdid.value)
)

function deviceByUdid(udid: string) {
  return deviceStore.devices.find(d => d.udid === udid)
}

function statusByUdid(udid: string): 'online' | 'offline' {
  const d = deviceStore.devices.find(d => d.udid === udid)
  return d ? (syncStore.deviceStatusMap[d.id] ?? 'online') : 'offline'
}

const wsTagType = computed(() => {
  if (wsStatus.value === 'connected') return 'success'
  if (wsStatus.value === 'connecting') return 'warning'
  return 'danger'
})

const wsStatusLabel = computed(() => ({
  connected: 'WS 已连接', connecting: '连接中...', disconnected: 'WS 已断开', error: 'WS 错误'
}[wsStatus.value] ?? wsStatus.value))

function sendAction(partial: GestureEvent) {
  send({ ...partial, sessionId, ts: Date.now() })
}

function sendText() {
  if (!inputText.value.trim()) return
  sendAction({ type: 'INPUT_EVENT', text: inputText.value.trim(), x: 0, y: 0 })
  inputText.value = ''
}

function sendKey(keyCode: number) {
  sendAction({ type: 'KEY_EVENT', keyCode, x: 0, y: 0 })
}

function removeSlave(udid: string) {
  slaveUdids.value = slaveUdids.value.filter(u => u !== udid)
}

function onSlavesAdded(udids: string[]) {
  slaveUdids.value.push(...udids)
}

async function handleCloseSession() {
  await sessionStore.close(Number(sessionId))
  router.push('/sessions')
}

onMounted(async () => {
  await deviceStore.fetchAll()
  const detail = sessionStore.getDetail(Number(sessionId))
  if (!detail) return
  syncStore.loadSession(detail)
  syncStore.startPolling()
  slaveUdids.value = detail.slaveDeviceIds
    .map(id => deviceStore.devices.find(d => d.id === id)?.udid ?? '')
    .filter(Boolean)
  connect(sessionId)
})

onUnmounted(() => {
  syncStore.stopPolling()
  disconnect()
})
</script>

<style scoped>
.console-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: #0a0f1e;
  color: #e2e8f0;
  overflow: hidden;
}
.status-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  border-bottom: 1px solid #1e293b;
  flex-shrink: 0;
}
.session-name { color: #a78bfa; font-weight: 600; font-size: 15px; }
.device-count { color: #64748b; font-size: 13px; }
.main-area {
  flex: 1;
  display: flex;
  overflow: hidden;
  gap: 12px;
  padding: 12px;
}
.master-panel {
  width: 360px;
  flex-shrink: 0;
  border: 2px solid #e94560;
  border-radius: 8px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}
.slave-panel {
  flex: 1;
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-content: flex-start;
  overflow-y: auto;
}
.add-btn {
  width: 220px;
  min-height: 140px;
  border: 1px dashed #334155;
  border-radius: 8px;
  background: none;
  color: #475569;
  cursor: pointer;
  font-size: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: color 0.2s, border-color 0.2s;
}
.add-btn:hover { color: #94a3b8; border-color: #475569; }
.bottom-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 16px;
  border-top: 1px solid #1e293b;
  flex-shrink: 0;
}
</style>
```

- [ ] **Step 2: Start the frontend dev server and verify the page loads**

```bash
cd /Users/mt/sync-platform/sync-frontend && npm run dev
```

Open `http://localhost:5173`, navigate to Sessions, enter a session. Verify:
- Left panel shows master device with "连接中…" overlay (or stream if device is connected)
- Right panel shows slave device tiles
- "+ 添加设备" button is visible

- [ ] **Step 3: Run the full backend test suite to catch regressions**

```bash
mvn test -pl sync-common,sync-core,sync-api -q
```

Expected: BUILD SUCCESS, all tests pass

- [ ] **Step 4: Commit**

```bash
git add sync-frontend/src/views/ConsoleView.vue
git commit -m "feat(frontend): refactor ConsoleView to left-master/right-slave group control layout"
```

---

## Self-Review

**Spec coverage check:**
- ✅ Left master panel fixed, right slave panel dynamic — Task 9
- ✅ scrcpy stream embedded in each device tile — Tasks 6, 7 (useScrcpy in both components)
- ✅ TAP/SWIPE/LONG_PRESS from mouse events — Task 5 (useGesture state machine)
- ✅ KEY_EVENT (返回/Home) — Task 9 (bottom toolbar)
- ✅ INPUT_EVENT (text input) — Task 9 (bottom toolbar)
- ✅ Gestures broadcast to master + all slaves — Task 2 (DirectDispatchService)
- ✅ Dynamic slave addition during session — Tasks 1, 3, 4, 8
- ✅ Remove slave from right panel — Task 7 (× button), Task 9 (removeSlave handler)
- ✅ CommandPusher TAP/SWIPE/LONG_PRESS/KEY_EVENT/INPUT_EVENT — already implemented, zero changes

**Type consistency check:**
- `GestureEvent = Omit<ActionMessage, 'sessionId' | 'ts'>` defined in `useGesture.ts` — used in MasterScreen emit and ConsoleView `sendAction` parameter. ✅
- `addSessionSlaves(id, deviceIds)` defined in Task 4, used in `AddSlaveDialog` Task 8. ✅
- `SessionService.addSlaves(Long, List<Long>)` defined in Task 1, called in `SessionController` Task 3. ✅
- `DirectDispatchService` imports `SyncSession` and `ArrayList` added in Task 2. ✅

# Scrcpy Screen Streaming Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Display live Android device screen in the browser using Sonic Agent's scrcpy WebSocket stream decoded with the WebCodecs API.

**Architecture:** The backend exposes a `GET /api/devices/{id}/stream-info` endpoint that returns the Sonic Agent WS URL (constructed from the `agents` table). The frontend connects directly to Sonic Agent's WS endpoint (`ws://{host}:{port}/websockets/android/screen/{key}/{udid}/{key}`), receives a TEXT message with dimensions then BINARY messages containing H.264 Annex B NAL units, and decodes them with `VideoDecoder` (WebCodecs API) rendered to a `<canvas>`.

**Tech Stack:** Spring Boot (backend), Vue 3 + TypeScript (frontend), WebCodecs API (`VideoDecoder`, `EncodedVideoChunk`), Vite dev proxy, Element Plus

---

## Scrcpy WS Protocol (confirmed by bytecode analysis)

When a client connects to `/websockets/android/screen/{key}/{udId}/{key}`:
1. **First message — TEXT**: `{"msg":"size","width":"1312","height":"2848"}` (values are strings)
2. **All subsequent messages — BINARY**: H.264 Annex B NAL units, split at start code boundaries (`00 00 00 01`). Each binary WS frame is one NAL unit (start code may or may not be included — handle both in parser).

NAL unit types used by H.264 / scrcpy:
- Type 7 (`0x67`) = SPS — configure VideoDecoder
- Type 8 (`0x68`) = PPS — configure VideoDecoder (comes right after SPS)
- Type 5 (`0x65`) = IDR keyframe — `EncodedVideoChunk` type `'key'`
- Type 1 (`0x61`) = non-IDR frame — `EncodedVideoChunk` type `'delta'`

---

## File Map

| File | Action | Purpose |
|------|--------|---------|
| `sync-api/.../controller/DeviceController.java` | Modify | Add `GET /api/devices/{id}/stream-info` endpoint |
| `sync-core/.../service/DeviceService.java` | Modify | Add `getStreamInfo(Long id)` method using AgentRepository |
| `sync-core/.../service/DeviceServiceTest.java` | Modify | Add test for `getStreamInfo` |
| `sync-frontend/src/types/index.ts` | Modify | Add `StreamInfo` interface |
| `sync-frontend/src/api/devices.ts` | Modify | Add `fetchStreamInfo(deviceId)` |
| `sync-frontend/src/composables/useScrcpy.ts` | Create | WebSocket + WebCodecs H.264 decoder |
| `sync-frontend/src/views/StreamView.vue` | Create | Full-screen stream page |
| `sync-frontend/src/router/index.ts` | Modify | Add `/devices/:id/stream` route |
| `sync-frontend/src/components/DeviceCard.vue` | Modify | Add "预览" button for online devices |
| `vite.config.ts` | Check | Ensure `/api` proxy is configured |

---

## Task 1: Backend — `getStreamInfo` in DeviceService

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/service/DeviceService.java`
- Modify: `sync-core/src/test/java/com/sync/core/service/DeviceServiceTest.java`

- [ ] **Step 1: Add `StreamInfo` record and `getStreamInfo` method to DeviceService**

Add the following at the bottom of `DeviceService.java`, before the closing `}`:

```java
public record StreamInfo(String wsUrl, int width, int height) {}

public Optional<StreamInfo> getStreamInfo(Long deviceId) {
    return deviceRepository.findById(deviceId).flatMap(device -> {
        return agentRepository.findByAgentId(device.getAgentId()).map(agent -> {
            String url = String.format(
                "ws://%s:%d/websockets/android/screen/%s/%s/%s",
                agent.getHost(), agent.getPort(),
                agent.getAgentId(), device.getUdid(), agent.getAgentId()
            );
            return new StreamInfo(url, device.getResolutionW(), device.getResolutionH());
        });
    });
}
```

Also add `AgentRepository` as a dependency at the top of `DeviceService`:

```java
private final AgentRepository agentRepository;
```

(Lombok `@RequiredArgsConstructor` already generates the constructor — just add the field.)

Also add the import at the top of the file:
```java
import com.sync.core.repository.AgentRepository;
```

- [ ] **Step 2: Write the test**

In `DeviceServiceTest.java`, add mock and test:

```java
@Mock AgentRepository agentRepository;
```

Add test method:
```java
@Test
void shouldReturnStreamInfo() {
    Device device = new Device();
    device.setId(1L);
    device.setUdid("UDID_001");
    device.setAgentId("agent_01");
    device.setResolutionW(1312);
    device.setResolutionH(2848);

    Agent agent = new Agent();
    agent.setAgentId("agent_01");
    agent.setHost("10.0.0.1");
    agent.setPort(7777);

    when(deviceRepository.findById(1L)).thenReturn(Optional.of(device));
    when(agentRepository.findByAgentId("agent_01")).thenReturn(Optional.of(agent));

    Optional<DeviceService.StreamInfo> info = deviceService.getStreamInfo(1L);

    assertTrue(info.isPresent());
    assertEquals(
        "ws://10.0.0.1:7777/websockets/android/screen/agent_01/UDID_001/agent_01",
        info.get().wsUrl()
    );
    assertEquals(1312, info.get().width());
    assertEquals(2848, info.get().height());
}
```

Also add the import for `Agent`:
```java
import com.sync.core.entity.Agent;
```

- [ ] **Step 3: Run test**

```bash
cd ~/sync-platform
mvn test -pl sync-core -Dtest=DeviceServiceTest -q
```

Expected: `BUILD SUCCESS`, all tests pass.

- [ ] **Step 4: Commit**

```bash
cd ~/sync-platform
git add sync-core/src/main/java/com/sync/core/service/DeviceService.java \
        sync-core/src/test/java/com/sync/core/service/DeviceServiceTest.java
git commit -m "feat: add DeviceService.getStreamInfo to look up scrcpy WS URL"
```

---

## Task 2: Backend — `GET /api/devices/{id}/stream-info` controller endpoint

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/DeviceController.java`

- [ ] **Step 1: Add the endpoint to DeviceController**

Replace the full content of `DeviceController.java`:

```java
package com.sync.api.controller;

import com.sync.core.entity.Device;
import com.sync.core.service.DeviceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/devices")
@RequiredArgsConstructor
public class DeviceController {

    private final DeviceService deviceService;

    @GetMapping
    public List<Device> listOnline() {
        return deviceService.listOnlineDevices();
    }

    @GetMapping("/{udid}/stream-url")
    public ResponseEntity<Map<String, String>> getStreamUrl(@PathVariable String udid) {
        String url = deviceService.getStreamUrl(udid);
        if (url == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(Map.of("streamUrl", url));
    }

    @GetMapping("/{id}/stream-info")
    public ResponseEntity<DeviceService.StreamInfo> getStreamInfo(@PathVariable Long id) {
        return deviceService.getStreamInfo(id)
            .map(ResponseEntity::ok)
            .orElse(ResponseEntity.notFound().build());
    }
}
```

- [ ] **Step 2: Build and verify**

```bash
cd ~/sync-platform
mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q
```

Expected: `BUILD SUCCESS` with no errors.

- [ ] **Step 3: Smoke test the endpoint**

Start sync-api if not running:
```bash
lsof -i:8080 | grep LISTEN || nohup mvn -f ~/sync-platform/sync-api/pom.xml spring-boot:run > /tmp/sync-api.log 2>&1 &
sleep 20
```

Get device ID from DB:
```bash
docker exec sync-mysql bash -c "MYSQL_PWD=sync123 mysql -u root sync_platform -se 'SELECT id, udid FROM devices LIMIT 1;'"
```

Call the endpoint (replace `1` with the actual device ID):
```bash
curl -s http://localhost:8080/api/devices/1/stream-info | python3 -m json.tool
```

Expected output (values will match your device):
```json
{
    "wsUrl": "ws://10.30.190.203:7777/websockets/android/screen/local-agent-001/ARMR024115007923/local-agent-001",
    "width": 1312,
    "height": 2848
}
```

- [ ] **Step 4: Commit**

```bash
cd ~/sync-platform
git add sync-api/src/main/java/com/sync/api/controller/DeviceController.java
git commit -m "feat: add GET /api/devices/{id}/stream-info endpoint"
```

---

## Task 3: Frontend — Types and API

**Files:**
- Modify: `sync-frontend/src/types/index.ts`
- Modify: `sync-frontend/src/api/devices.ts`

- [ ] **Step 1: Add `StreamInfo` to types**

In `sync-frontend/src/types/index.ts`, add after the existing interfaces:

```typescript
export interface StreamInfo {
  wsUrl: string
  width: number
  height: number
}
```

- [ ] **Step 2: Add `fetchStreamInfo` to devices API**

Replace the full content of `sync-frontend/src/api/devices.ts`:

```typescript
import http from './http'
import type { Device, StreamInfo } from '../types'

export const fetchDevices = (): Promise<Device[]> =>
  http.get<Device[]>('/devices').then(r => r.data)

export const fetchStreamUrl = (udid: string): Promise<string> =>
  http.get<{ streamUrl: string }>(`/devices/${udid}/stream-url`).then(r => r.data.streamUrl)

export const fetchStreamInfo = (deviceId: number): Promise<StreamInfo> =>
  http.get<StreamInfo>(`/devices/${deviceId}/stream-info`).then(r => r.data)
```

- [ ] **Step 3: Verify Vite proxy config**

Read `sync-frontend/vite.config.ts`. Confirm it has a proxy entry for `/api` → `http://localhost:8080`. If not, add it:

```typescript
server: {
  proxy: {
    '/api': 'http://localhost:8080'
  }
}
```

- [ ] **Step 4: Commit**

```bash
cd ~/sync-platform/sync-frontend
git add src/types/index.ts src/api/devices.ts
git commit -m "feat: add StreamInfo type and fetchStreamInfo API call"
```

---

## Task 4: Frontend — `useScrcpy.ts` composable

**Files:**
- Create: `sync-frontend/src/composables/useScrcpy.ts`

This composable handles everything: WebSocket connection, H.264 NAL unit parsing, VideoDecoder lifecycle, and canvas rendering.

- [ ] **Step 1: Create the file**

Create `sync-frontend/src/composables/useScrcpy.ts` with the following content:

```typescript
import { ref, onUnmounted } from 'vue'

export type ScrcpyStatus = 'idle' | 'connecting' | 'streaming' | 'error'

export function useScrcpy() {
  const status = ref<ScrcpyStatus>('idle')
  const errorMsg = ref<string | null>(null)
  const frameWidth = ref(0)
  const frameHeight = ref(0)

  let ws: WebSocket | null = null
  let decoder: VideoDecoder | null = null
  let canvas: HTMLCanvasElement | null = null
  let ctx: CanvasRenderingContext2D | null = null
  let frameTs = 0

  // ── NAL unit helpers ──────────────────────────────────────────────

  /** Find index of next Annex B start code (00 00 00 01) at or after `from`. Returns -1 if not found. */
  function findStartCode(buf: Uint8Array, from: number): number {
    for (let i = from; i <= buf.length - 4; i++) {
      if (buf[i] === 0 && buf[i+1] === 0 && buf[i+2] === 0 && buf[i+3] === 1) return i
    }
    return -1
  }

  /** Strip leading Annex B start code (00 00 00 01 or 00 00 01) and return raw NAL bytes. */
  function stripStartCode(data: Uint8Array): Uint8Array {
    if (data.length >= 4 && data[0] === 0 && data[1] === 0 && data[2] === 0 && data[3] === 1)
      return data.slice(4)
    if (data.length >= 3 && data[0] === 0 && data[1] === 0 && data[2] === 1)
      return data.slice(3)
    return data
  }

  /** NAL unit type (lower 5 bits of first byte after stripping start code). */
  function nalType(data: Uint8Array): number {
    const raw = stripStartCode(data)
    return raw.length > 0 ? raw[0] & 0x1f : 0
  }

  // ── VideoDecoder setup ────────────────────────────────────────────

  function buildAvcC(spsRaw: Uint8Array, ppsRaw: Uint8Array): Uint8Array {
    // AVCDecoderConfigurationRecord per ISO 14496-15
    const buf = new Uint8Array(11 + spsRaw.length + ppsRaw.length)
    let i = 0
    buf[i++] = 1           // configurationVersion
    buf[i++] = spsRaw[1]   // AVCProfileIndication
    buf[i++] = spsRaw[2]   // profile_compatibility
    buf[i++] = spsRaw[3]   // AVCLevelIndication
    buf[i++] = 0xff        // lengthSizeMinusOne = 3 → 4-byte NALU length prefix
    buf[i++] = 0xe1        // numSequenceParameterSets = 1
    buf[i++] = (spsRaw.length >> 8) & 0xff
    buf[i++] = spsRaw.length & 0xff
    buf.set(spsRaw, i); i += spsRaw.length
    buf[i++] = 1           // numPictureParameterSets = 1
    buf[i++] = (ppsRaw.length >> 8) & 0xff
    buf[i++] = ppsRaw.length & 0xff
    buf.set(ppsRaw, i)
    return buf
  }

  function codecStringFromSps(spsRaw: Uint8Array): string {
    const p = spsRaw[1].toString(16).padStart(2, '0')
    const c = spsRaw[2].toString(16).padStart(2, '0')
    const l = spsRaw[3].toString(16).padStart(2, '0')
    return `avc1.${p}${c}${l}`
  }

  /** Convert one NAL unit from Annex B to AVCC (4-byte big-endian size prefix). */
  function toAvcc(nalRaw: Uint8Array): Uint8Array {
    const out = new Uint8Array(4 + nalRaw.length)
    const dv = new DataView(out.buffer)
    dv.setUint32(0, nalRaw.length, false)
    out.set(nalRaw, 4)
    return out
  }

  let pendingSps: Uint8Array | null = null
  let pendingPps: Uint8Array | null = null

  function initDecoder(spsRaw: Uint8Array, ppsRaw: Uint8Array) {
    if (decoder) {
      decoder.close()
      decoder = null
    }
    const codecStr = codecStringFromSps(spsRaw)
    const avcC = buildAvcC(spsRaw, ppsRaw)

    decoder = new VideoDecoder({
      output(frame) {
        if (ctx && canvas) {
          ctx.drawImage(frame, 0, 0, canvas.width, canvas.height)
        }
        frame.close()
      },
      error(e) {
        console.error('[scrcpy] VideoDecoder error:', e)
        status.value = 'error'
        errorMsg.value = e.message
      }
    })

    decoder.configure({
      codec: codecStr,
      description: avcC,
      optimizeForLatency: true
    })

    console.log('[scrcpy] VideoDecoder configured:', codecStr)
    status.value = 'streaming'
  }

  // ── Frame feeding ─────────────────────────────────────────────────

  /** Feed a single binary WS message (one NAL unit, Annex B) to the decoder. */
  function feedNal(data: Uint8Array) {
    const type = nalType(data)
    const raw = stripStartCode(data)

    if (type === 7) {
      // SPS
      pendingSps = raw
    } else if (type === 8) {
      // PPS — configure decoder once we have both SPS and PPS
      pendingPps = raw
      if (pendingSps) {
        initDecoder(pendingSps, pendingPps)
      }
    } else if (type === 5 || type === 1) {
      // IDR or non-IDR frame
      if (!decoder || decoder.state !== 'configured') return
      const avcc = toAvcc(raw)
      frameTs += 33333 // ~30fps timestamp increment in microseconds
      decoder.decode(new EncodedVideoChunk({
        type: type === 5 ? 'key' : 'delta',
        timestamp: frameTs,
        data: avcc
      }))
    }
    // NAL types 6 (SEI), 9 (AUD), etc. are silently ignored
  }

  // ── WebSocket ─────────────────────────────────────────────────────

  function connect(wsUrl: string, targetCanvas: HTMLCanvasElement) {
    disconnect()
    canvas = targetCanvas
    ctx = canvas.getContext('2d')
    status.value = 'connecting'
    errorMsg.value = null
    pendingSps = null
    pendingPps = null
    frameTs = 0

    ws = new WebSocket(wsUrl)
    ws.binaryType = 'arraybuffer'

    ws.onopen = () => {
      console.log('[scrcpy] WebSocket connected')
    }

    ws.onmessage = (event) => {
      if (typeof event.data === 'string') {
        // First message: {"msg":"size","width":"1312","height":"2848"}
        try {
          const msg = JSON.parse(event.data)
          if (msg.msg === 'size') {
            frameWidth.value = parseInt(msg.width)
            frameHeight.value = parseInt(msg.height)
            canvas!.width = frameWidth.value
            canvas!.height = frameHeight.value
            console.log('[scrcpy] Canvas sized to', frameWidth.value, 'x', frameHeight.value)
          }
        } catch {
          // ignore non-JSON text
        }
      } else {
        // Binary: one H.264 NAL unit
        feedNal(new Uint8Array(event.data as ArrayBuffer))
      }
    }

    ws.onerror = (e) => {
      console.error('[scrcpy] WebSocket error', e)
      status.value = 'error'
      errorMsg.value = 'WebSocket connection failed'
    }

    ws.onclose = (e) => {
      console.log('[scrcpy] WebSocket closed', e.code, e.reason)
      if (status.value === 'streaming' || status.value === 'connecting') {
        status.value = 'idle'
      }
    }
  }

  function disconnect() {
    if (ws) {
      ws.close()
      ws = null
    }
    if (decoder) {
      decoder.close()
      decoder = null
    }
    pendingSps = null
    pendingPps = null
    status.value = 'idle'
  }

  onUnmounted(disconnect)

  return { connect, disconnect, status, errorMsg, frameWidth, frameHeight }
}
```

- [ ] **Step 2: Commit**

```bash
cd ~/sync-platform/sync-frontend
git add src/composables/useScrcpy.ts
git commit -m "feat: add useScrcpy composable (WebCodecs H.264 decoder)"
```

---

## Task 5: Frontend — `StreamView.vue`

**Files:**
- Create: `sync-frontend/src/views/StreamView.vue`

- [ ] **Step 1: Create StreamView.vue**

```vue
<template>
  <div class="stream-view">
    <div class="stream-header">
      <el-button text @click="$router.back()">← 返回</el-button>
      <span class="device-title" v-if="device">
        {{ device.brand }} {{ device.model }}
        <span class="udid">{{ device.udid }}</span>
      </span>
      <span class="stream-status" :class="status">{{ statusLabel }}</span>
    </div>

    <div class="canvas-wrap" ref="wrapRef">
      <canvas ref="canvasRef" class="stream-canvas" />
      <div v-if="status !== 'streaming'" class="overlay">
        <span v-if="status === 'connecting'">连接中…</span>
        <span v-else-if="status === 'error'" class="err">{{ errorMsg || '连接失败' }}</span>
        <span v-else>等待画面…</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { fetchStreamInfo } from '../api/devices'
import { useDeviceStore } from '../stores/useDeviceStore'
import { useScrcpy } from '../composables/useScrcpy'

const route = useRoute()
const deviceId = Number(route.params.id)

const deviceStore = useDeviceStore()
const device = computed(() => deviceStore.devices.find(d => d.id === deviceId))

const canvasRef = ref<HTMLCanvasElement>()
const { connect, status, errorMsg } = useScrcpy()

const statusLabel = computed(() => ({
  idle: '空闲',
  connecting: '连接中',
  streaming: '推流中',
  error: '错误'
}[status.value]))

onMounted(async () => {
  if (deviceStore.devices.length === 0) await deviceStore.fetchAll()
  try {
    const info = await fetchStreamInfo(deviceId)
    connect(info.wsUrl, canvasRef.value!)
  } catch (e) {
    console.error('Failed to fetch stream info', e)
  }
})
</script>

<style scoped>
.stream-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: #0a0f1e;
  color: #e2e8f0;
}
.stream-header {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 10px 16px;
  border-bottom: 1px solid #1e293b;
  flex-shrink: 0;
}
.device-title {
  font-size: 14px;
  font-weight: 600;
}
.udid {
  font-size: 11px;
  color: #64748b;
  margin-left: 8px;
}
.stream-status {
  margin-left: auto;
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 4px;
}
.stream-status.streaming { background: #14532d; color: #4ade80; }
.stream-status.connecting { background: #1e3a5f; color: #60a5fa; }
.stream-status.error { background: #450a0a; color: #f87171; }
.stream-status.idle { background: #1e293b; color: #64748b; }
.canvas-wrap {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
  overflow: hidden;
}
.stream-canvas {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
  display: block;
}
.overlay {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0,0,0,0.6);
  font-size: 16px;
  color: #94a3b8;
}
.overlay .err { color: #f87171; }
</style>
```

- [ ] **Step 2: Commit**

```bash
cd ~/sync-platform/sync-frontend
git add src/views/StreamView.vue
git commit -m "feat: add StreamView for scrcpy screen preview"
```

---

## Task 6: Frontend — Router + DeviceCard "预览" button

**Files:**
- Modify: `sync-frontend/src/router/index.ts`
- Modify: `sync-frontend/src/components/DeviceCard.vue`

- [ ] **Step 1: Add route to router**

Replace `sync-frontend/src/router/index.ts`:

```typescript
import { createRouter, createWebHistory } from 'vue-router'
import DevicesView from '../views/DevicesView.vue'
import SessionsView from '../views/SessionsView.vue'
import ConsoleView from '../views/ConsoleView.vue'
import StreamView from '../views/StreamView.vue'

export default createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/devices' },
    { path: '/devices', component: DevicesView },
    { path: '/devices/:id/stream', component: StreamView },
    { path: '/sessions', component: SessionsView },
    { path: '/console/:sessionId', component: ConsoleView }
  ]
})
```

- [ ] **Step 2: Add "预览" button to DeviceCard**

Replace `sync-frontend/src/components/DeviceCard.vue`:

```vue
<template>
  <div
    class="device-card"
    :class="{ offline: device.status !== 'online', selected: modelValue }"
  >
    <div class="status-dot" :class="device.status === 'online' ? 'online' : 'offline'" />
    <div class="brand">{{ device.brand }}</div>
    <div class="model">{{ device.model }}</div>
    <div class="meta">Android {{ device.androidVersion }} · {{ device.resolutionW }}×{{ device.resolutionH }}</div>
    <div class="udid">{{ device.udid }}</div>
    <div class="card-footer">
      <el-checkbox
        v-if="device.status === 'online'"
        :model-value="modelValue"
        @change="(v: boolean) => emit('update:modelValue', v)"
      />
      <span v-else class="offline-label">离线</span>
      <el-button
        v-if="device.status === 'online'"
        size="small"
        type="primary"
        text
        @click.stop="$router.push(`/devices/${device.id}/stream`)"
      >预览</el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { useRouter } from 'vue-router'
import type { Device } from '../types'

const $router = useRouter()
defineProps<{ device: Device; modelValue: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()
</script>

<style scoped>
.device-card {
  background: #0f172a;
  border: 1px solid #1e40af;
  border-radius: 8px;
  padding: 14px;
  position: relative;
  transition: border-color 0.2s;
}
.device-card.selected { border-color: #a78bfa; }
.device-card.offline { opacity: 0.5; border-color: #374151; }
.status-dot {
  position: absolute; top: 10px; right: 10px;
  width: 8px; height: 8px; border-radius: 50%;
}
.status-dot.online { background: #4ade80; }
.status-dot.offline { background: #ef4444; }
.brand { font-size: 11px; color: #64748b; }
.model { font-size: 14px; color: #e2e8f0; font-weight: 600; margin: 2px 0; }
.meta { font-size: 11px; color: #94a3b8; }
.udid { font-size: 10px; color: #475569; margin-top: 2px; }
.card-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 8px;
}
.offline-label { font-size: 11px; color: #ef4444; }
</style>
```

- [ ] **Step 3: Start frontend and verify navigation**

```bash
cd ~/sync-platform/sync-frontend
npm run dev > /tmp/sync-frontend.log 2>&1 &
```

Open http://localhost:5173 → go to Devices → click "预览" on online device → should navigate to `/devices/{id}/stream`.

- [ ] **Step 4: Commit**

```bash
cd ~/sync-platform/sync-frontend
git add src/router/index.ts src/components/DeviceCard.vue
git commit -m "feat: add stream route and preview button to DeviceCard"
```

---

## Task 7: End-to-end verification

- [ ] **Step 1: Ensure all services are running**

```bash
docker ps | grep -E "mysql|redis|rabbit"
lsof -i:8080 | grep LISTEN   # sync-api
pgrep -fl sonic-agent         # Sonic Agent
lsof -i:5173 | grep LISTEN   # frontend
adb devices                   # Android device shows as 'device'
```

- [ ] **Step 2: Trigger scrcpy stream from frontend**

1. Open http://localhost:5173
2. Navigate to Devices
3. Click "预览" next to the online device
4. Observe: header shows "连接中", then switches to "推流中" once first frame arrives
5. Canvas shows the live Android screen

- [ ] **Step 3: Check browser DevTools for errors**

Open DevTools → Console. Expected:
- `[scrcpy] WebSocket connected`
- `[scrcpy] Canvas sized to 1312 x 2848`
- `[scrcpy] VideoDecoder configured: avc1.XXXXXX`

No red errors.

- [ ] **Step 4: Check that back button works**

Click "← 返回" → returns to Devices list. Verify no memory leaks (WS closed).

---

## Troubleshooting

**If `status` stays at `connecting` (WebSocket never opens):**
- Check Sonic Agent is running: `pgrep -fl sonic-agent`
- Verify the Vite proxy: `curl http://localhost:5173/api/devices/1/stream-info` should return JSON (not 404)
- The WS URL connects to Sonic Agent directly (not through Vite proxy) — make sure the URL uses the LAN IP (`10.30.190.203`), not `localhost`, since Sonic Agent is bound to the LAN interface. Check `~/sonic/config/application-sonic-agent.yml` for `sonic.agent.host`.

**If VideoDecoder throws `NotSupportedError`:**
- The codec string from SPS might not match. Log `codecStr` in `codecStringFromSps` and check if Chrome supports it.
- Fallback: hardcode `codec: 'avc1.42E01E'` in `initDecoder`.

**If canvas shows first frame but then freezes:**
- scrcpy may be sending delta frames before a new keyframe after decoder init. Log NAL types received.
- Add `decoder.flush()` after configuring.

**If NAL type is always 0 (parsing issue):**
- The binary WS frames might include the start code (00 00 00 01) prefix. The `stripStartCode` function handles this — verify by logging `data[0], data[1], data[2], data[3]` in `feedNal`.

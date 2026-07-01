# Vue3 Sync Frontend Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 `~/sync-platform/sync-frontend` 下搭建 Vue3 + Element Plus 前端，实现设备管理、会话列表、同步控制台三个页面，通过 WebSocket 向后端发送操控指令实现多设备同步操控。

**Architecture:** Pinia + Composable 分层。三个 Store 分别管理设备、会话、同步状态；`useSyncWs` composable 封装 WebSocket 连接与重连；`api/` 层集中 HTTP 调用；组件只依赖 Store 和 Composable，不直接调用 axios。

**Tech Stack:** Vue3 (Composition API) + TypeScript + Vite + Pinia + Vue Router 4 + Element Plus + axios + Vitest + @vue/test-utils

**Spec:** `docs/superpowers/specs/2026-05-19-sync-frontend-design.md`

---

## 文件清单

| 文件 | 职责 |
|------|------|
| `src/main.ts` | 应用入口，挂载 Pinia/Router/ElementPlus |
| `src/App.vue` | 侧边导航 + `<router-view>` |
| `src/types/index.ts` | 所有共享 TypeScript 接口 |
| `src/api/http.ts` | axios 实例（baseURL=/api） |
| `src/api/devices.ts` | GET /api/devices, GET /api/devices/{udid}/stream-url |
| `src/api/sessions.ts` | GET/POST /api/sessions, POST /api/sessions/{id}/close |
| `src/api/ocr.ts` | POST /api/ocr/click |
| `src/composables/useSyncWs.ts` | WebSocket 封装，自动重连，send/status |
| `src/stores/useDeviceStore.ts` | 设备列表状态 |
| `src/stores/useSessionStore.ts` | 会话列表状态，含 slaveDeviceIds 扩展 |
| `src/stores/useSyncStore.ts` | 当前会话、设备在线状态轮询 |
| `src/router/index.ts` | 路由表 |
| `src/components/DeviceCard.vue` | 设备卡片（勾选、状态点） |
| `src/components/DeviceScreen.vue` | 单设备投屏区（主控绑定点击事件） |
| `src/components/SyncCanvas.vue` | 多屏 CSS Grid 容器 |
| `src/views/DevicesView.vue` | 设备管理页 |
| `src/views/SessionsView.vue` | 会话列表页（含创建 Dialog） |
| `src/views/ConsoleView.vue` | 同步控制台页 |
| `src/test/setup.ts` | Vitest 全局配置 |
| `src/composables/__tests__/useSyncWs.test.ts` | WS composable 单元测试 |
| `src/stores/__tests__/useDeviceStore.test.ts` | 设备 Store 测试 |
| `src/stores/__tests__/useSessionStore.test.ts` | 会话 Store 测试 |
| `src/stores/__tests__/useSyncStore.test.ts` | 同步 Store 测试 |
| `src/components/__tests__/DeviceScreen.test.ts` | 坐标计算测试 |

---

## Task 1: 项目脚手架

**Files:**
- Create: `sync-frontend/` (整个目录)
- Create: `sync-frontend/vite.config.ts`
- Create: `sync-frontend/src/test/setup.ts`

- [ ] **Step 1: 创建 Vite + Vue3 + TypeScript 项目**

```bash
cd ~/sync-platform
npm create vite@latest sync-frontend -- --template vue-ts
```

当提示 "Ok to proceed?" 时输入 y。

- [ ] **Step 2: 安装运行时依赖**

```bash
cd ~/sync-platform/sync-frontend
npm install element-plus pinia vue-router@4 axios
```

- [ ] **Step 3: 安装开发/测试依赖**

```bash
npm install -D vitest @vue/test-utils jsdom @pinia/testing
```

- [ ] **Step 4: 覆写 `vite.config.ts`**

```typescript
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    proxy: {
      '/api': 'http://localhost:8080',
      '/ws': { target: 'ws://localhost:8080', ws: true, changeOrigin: true }
    }
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['src/test/setup.ts']
  }
})
```

- [ ] **Step 5: 创建测试全局配置 `src/test/setup.ts`**

```typescript
import { config } from '@vue/test-utils'
import ElementPlus from 'element-plus'

config.global.plugins = [ElementPlus]
```

- [ ] **Step 6: 删除脚手架自动生成的无关文件**

```bash
rm -rf src/components/HelloWorld.vue src/assets/vue.svg public/vite.svg
```

- [ ] **Step 7: 验证项目启动正常**

```bash
npm run dev
```

预期：终端输出 `Local: http://localhost:5173/`，浏览器打开无报错。Ctrl+C 退出。

- [ ] **Step 8: 提交**

```bash
cd ~/sync-platform
git add sync-frontend
git commit -m "feat: scaffold Vue3 + Vite + Element Plus frontend"
```

---

## Task 2: 类型定义

**Files:**
- Create: `sync-frontend/src/types/index.ts`

- [ ] **Step 1: 创建 `src/types/index.ts`**

```typescript
export interface Device {
  id: number
  udid: string
  model: string
  brand: string
  androidVersion: string
  resolutionW: number
  resolutionH: number
  agentId: string
  status: string
}

export interface SyncSession {
  id: number
  name: string
  masterDeviceId: number
  status: string
  createdBy: string
  createdAt: string
  closedAt: string | null
}

// 前端扩展：创建会话时合并存储从设备 ID（后端 SyncSession 实体不含此字段）
export interface SessionDetail extends SyncSession {
  slaveDeviceIds: number[]
}

export type ActionType = 'TAP' | 'SWIPE' | 'LONG_PRESS' | 'KEY_EVENT' | 'INPUT_EVENT' | 'UNLOCK'

export interface ActionMessage {
  sessionId: string
  type: ActionType
  x: number       // 相对坐标 0~1
  y: number
  x2?: number     // SWIPE 终点
  y2?: number
  duration?: number
  text?: string   // INPUT_EVENT
  keyCode?: number // KEY_EVENT
  ts: number
}

export interface CreateSessionRequest {
  name: string
  masterDeviceId: number
  slaveDeviceIds: number[]
  createdBy: string
}

export interface OcrClickResponse {
  found: boolean
  x: number
  y: number
}
```

- [ ] **Step 2: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/types
git commit -m "feat: add shared TypeScript type definitions"
```

---

## Task 3: HTTP 客户端与 API 层

**Files:**
- Create: `sync-frontend/src/api/http.ts`
- Create: `sync-frontend/src/api/devices.ts`
- Create: `sync-frontend/src/api/sessions.ts`
- Create: `sync-frontend/src/api/ocr.ts`

- [ ] **Step 1: 创建 `src/api/http.ts`**

```typescript
import axios from 'axios'

const http = axios.create({ baseURL: '/api' })

export default http
```

- [ ] **Step 2: 创建 `src/api/devices.ts`**

```typescript
import http from './http'
import type { Device } from '../types'

export const fetchDevices = (): Promise<Device[]> =>
  http.get<Device[]>('/devices').then(r => r.data)

export const fetchStreamUrl = (udid: string): Promise<string> =>
  http.get<{ streamUrl: string }>(`/devices/${udid}/stream-url`).then(r => r.data.streamUrl)
```

- [ ] **Step 3: 创建 `src/api/sessions.ts`**

```typescript
import http from './http'
import type { SyncSession, CreateSessionRequest } from '../types'

export const fetchSessions = (): Promise<SyncSession[]> =>
  http.get<SyncSession[]>('/sessions').then(r => r.data)

export const createSession = (req: CreateSessionRequest): Promise<SyncSession> =>
  http.post<SyncSession>('/sessions', req).then(r => r.data)

export const closeSession = (id: number): Promise<void> =>
  http.post(`/sessions/${id}/close`).then(() => undefined)
```

- [ ] **Step 4: 创建 `src/api/ocr.ts`**

```typescript
import http from './http'
import type { OcrClickResponse } from '../types'

export const ocrClick = (image: string, text: string): Promise<OcrClickResponse> =>
  http.post<OcrClickResponse>('/ocr/click', { image, text }).then(r => r.data)
```

- [ ] **Step 5: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/api
git commit -m "feat: add HTTP client and API layer"
```

---

## Task 4: useSyncWs Composable

**Files:**
- Create: `sync-frontend/src/composables/useSyncWs.ts`
- Create: `sync-frontend/src/composables/__tests__/useSyncWs.test.ts`

- [ ] **Step 1: 写失败测试 `src/composables/__tests__/useSyncWs.test.ts`**

```typescript
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { defineComponent, nextTick } from 'vue'
import { useSyncWs } from '../useSyncWs'

// Mock WebSocket
class MockWebSocket {
  static instances: MockWebSocket[] = []
  url: string
  onopen: (() => void) | null = null
  onclose: (() => void) | null = null
  onerror: (() => void) | null = null
  readyState = 0
  sentMessages: string[] = []

  constructor(url: string) {
    this.url = url
    MockWebSocket.instances.push(this)
  }
  send(data: string) { this.sentMessages.push(data) }
  close() { this.onclose?.() }
  simulateOpen() { this.readyState = 1; this.onopen?.() }
  simulateError() { this.onerror?.() }
}

vi.stubGlobal('WebSocket', MockWebSocket)

describe('useSyncWs', () => {
  beforeEach(() => { MockWebSocket.instances = [] })
  afterEach(() => { vi.restoreAllMocks() })

  it('初始状态为 disconnected', () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    expect(wrapper.vm.status).toBe('disconnected')
  })

  it('connect 后状态变为 connecting', () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    expect(wrapper.vm.status).toBe('connecting')
  })

  it('WebSocket onopen 后状态变为 connected', async () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    MockWebSocket.instances[0].simulateOpen()
    await nextTick()
    expect(wrapper.vm.status).toBe('connected')
  })

  it('connected 时 send 发送序列化消息', async () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    MockWebSocket.instances[0].simulateOpen()
    await nextTick()
    wrapper.vm.send({ sessionId: '42', type: 'TAP', x: 0.5, y: 0.3, ts: 1000 })
    expect(MockWebSocket.instances[0].sentMessages).toHaveLength(1)
    expect(JSON.parse(MockWebSocket.instances[0].sentMessages[0])).toMatchObject({ type: 'TAP', x: 0.5 })
  })

  it('未连接时 send 静默丢弃', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.send({ sessionId: '42', type: 'TAP', x: 0.5, y: 0.3, ts: 1000 })
    expect(warn).toHaveBeenCalled()
    expect(MockWebSocket.instances).toHaveLength(0)
  })

  it('disconnect 后状态变为 disconnected', async () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    MockWebSocket.instances[0].simulateOpen()
    await nextTick()
    wrapper.vm.disconnect()
    expect(wrapper.vm.status).toBe('disconnected')
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

```bash
cd ~/sync-platform/sync-frontend
npx vitest run src/composables/__tests__/useSyncWs.test.ts
```

预期：FAIL — `Cannot find module '../useSyncWs'`

- [ ] **Step 3: 实现 `src/composables/useSyncWs.ts`**

```typescript
import { ref, onUnmounted } from 'vue'
import type { ActionMessage } from '../types'

type WsStatus = 'disconnected' | 'connecting' | 'connected' | 'error'

export function useSyncWs() {
  const status = ref<WsStatus>('disconnected')
  let ws: WebSocket | null = null
  let retryCount = 0
  let retryTimer: ReturnType<typeof setTimeout> | null = null

  function _connect(sessionId: string) {
    status.value = 'connecting'
    ws = new WebSocket('/ws/sync')

    ws.onopen = () => {
      status.value = 'connected'
      retryCount = 0
    }

    ws.onclose = () => {
      if (status.value !== 'disconnected') {
        status.value = 'disconnected'
        _retry(sessionId)
      }
    }

    ws.onerror = () => {
      status.value = 'error'
      ws?.close()
    }
  }

  function _retry(sessionId: string) {
    if (retryCount >= 3) return
    const delay = Math.pow(2, retryCount) * 1000
    retryTimer = setTimeout(() => {
      retryCount++
      _connect(sessionId)
    }, delay)
  }

  function connect(sessionId: string) {
    retryCount = 0
    _connect(sessionId)
  }

  function disconnect() {
    if (retryTimer) clearTimeout(retryTimer)
    retryCount = 3
    ws?.close()
    ws = null
    status.value = 'disconnected'
  }

  function send(action: ActionMessage) {
    if (status.value !== 'connected' || !ws) {
      console.warn('[useSyncWs] not connected, dropping:', action.type)
      return
    }
    ws.send(JSON.stringify(action))
  }

  onUnmounted(() => disconnect())

  return { connect, disconnect, send, status }
}
```

- [ ] **Step 4: 运行测试确认全部通过**

```bash
npx vitest run src/composables/__tests__/useSyncWs.test.ts
```

预期：5 tests passed

- [ ] **Step 5: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/composables
git commit -m "feat: add useSyncWs composable with reconnect and tests"
```

---

## Task 5: useDeviceStore

**Files:**
- Create: `sync-frontend/src/stores/useDeviceStore.ts`
- Create: `sync-frontend/src/stores/__tests__/useDeviceStore.test.ts`

- [ ] **Step 1: 写失败测试**

```typescript
// src/stores/__tests__/useDeviceStore.test.ts
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useDeviceStore } from '../useDeviceStore'
import * as devicesApi from '../../api/devices'
import type { Device } from '../../types'

const mockDevices: Device[] = [
  { id: 1, udid: 'abc', model: 'Note 12', brand: 'Xiaomi', androidVersion: '13',
    resolutionW: 1080, resolutionH: 2400, agentId: 'agent-1', status: 'online' }
]

describe('useDeviceStore', () => {
  beforeEach(() => { setActivePinia(createPinia()) })

  it('初始 devices 为空数组', () => {
    const store = useDeviceStore()
    expect(store.devices).toEqual([])
  })

  it('fetchAll 成功后更新 devices', async () => {
    vi.spyOn(devicesApi, 'fetchDevices').mockResolvedValue(mockDevices)
    const store = useDeviceStore()
    await store.fetchAll()
    expect(store.devices).toEqual(mockDevices)
    expect(store.loading).toBe(false)
  })

  it('fetchAll 失败后设置 error', async () => {
    vi.spyOn(devicesApi, 'fetchDevices').mockRejectedValue(new Error('network'))
    const store = useDeviceStore()
    await store.fetchAll()
    expect(store.error).toBe('获取设备列表失败')
    expect(store.devices).toEqual([])
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

```bash
cd ~/sync-platform/sync-frontend
npx vitest run src/stores/__tests__/useDeviceStore.test.ts
```

预期：FAIL — `Cannot find module '../useDeviceStore'`

- [ ] **Step 3: 实现 `src/stores/useDeviceStore.ts`**

```typescript
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { fetchDevices } from '../api/devices'
import type { Device } from '../types'

export const useDeviceStore = defineStore('device', () => {
  const devices = ref<Device[]>([])
  const loading = ref(false)
  const error = ref<string | null>(null)

  async function fetchAll() {
    loading.value = true
    error.value = null
    try {
      devices.value = await fetchDevices()
    } catch {
      error.value = '获取设备列表失败'
    } finally {
      loading.value = false
    }
  }

  return { devices, loading, error, fetchAll }
})
```

- [ ] **Step 4: 运行测试确认全部通过**

```bash
npx vitest run src/stores/__tests__/useDeviceStore.test.ts
```

预期：3 tests passed

- [ ] **Step 5: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/stores/useDeviceStore.ts sync-frontend/src/stores/__tests__/useDeviceStore.test.ts
git commit -m "feat: add useDeviceStore with tests"
```

---

## Task 6: useSessionStore

**Files:**
- Create: `sync-frontend/src/stores/useSessionStore.ts`
- Create: `sync-frontend/src/stores/__tests__/useSessionStore.test.ts`

- [ ] **Step 1: 写失败测试**

```typescript
// src/stores/__tests__/useSessionStore.test.ts
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useSessionStore } from '../useSessionStore'
import * as sessionsApi from '../../api/sessions'
import type { SyncSession } from '../../types'

const mockSession: SyncSession = {
  id: 1, name: '测试会话', masterDeviceId: 1, status: 'active',
  createdBy: 'admin', createdAt: '2026-05-19T00:00:00', closedAt: null
}

describe('useSessionStore', () => {
  beforeEach(() => { setActivePinia(createPinia()) })

  it('create 返回带 slaveDeviceIds 的 SessionDetail', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    const store = useSessionStore()
    const detail = await store.create({
      name: '测试会话', masterDeviceId: 1, slaveDeviceIds: [2, 3], createdBy: 'admin'
    })
    expect(detail.slaveDeviceIds).toEqual([2, 3])
    expect(detail.id).toBe(1)
  })

  it('create 后 sessions 列表包含新会话', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    const store = useSessionStore()
    await store.create({
      name: '测试会话', masterDeviceId: 1, slaveDeviceIds: [2], createdBy: 'admin'
    })
    expect(store.sessions).toHaveLength(1)
    expect(store.sessions[0].slaveDeviceIds).toEqual([2])
  })

  it('close 将会话状态更新为 closed', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    vi.spyOn(sessionsApi, 'closeSession').mockResolvedValue(undefined)
    const store = useSessionStore()
    await store.create({ name: '测试', masterDeviceId: 1, slaveDeviceIds: [2], createdBy: 'admin' })
    await store.close(1)
    expect(store.sessions[0].status).toBe('closed')
  })

  it('getDetail 按 id 返回会话详情', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    const store = useSessionStore()
    await store.create({ name: '测试', masterDeviceId: 1, slaveDeviceIds: [2], createdBy: 'admin' })
    expect(store.getDetail(1)?.slaveDeviceIds).toEqual([2])
    expect(store.getDetail(99)).toBeUndefined()
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

```bash
npx vitest run src/stores/__tests__/useSessionStore.test.ts
```

预期：FAIL — `Cannot find module '../useSessionStore'`

- [ ] **Step 3: 实现 `src/stores/useSessionStore.ts`**

```typescript
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { fetchSessions, createSession, closeSession } from '../api/sessions'
import type { SessionDetail, CreateSessionRequest } from '../types'

export const useSessionStore = defineStore('session', () => {
  const sessions = ref<SessionDetail[]>([])
  const loading = ref(false)
  const error = ref<string | null>(null)

  async function fetchAll() {
    loading.value = true
    error.value = null
    try {
      const raw = await fetchSessions()
      sessions.value = raw.map(s => {
        const existing = sessions.value.find(e => e.id === s.id)
        return { ...s, slaveDeviceIds: existing?.slaveDeviceIds ?? [] }
      })
    } catch {
      error.value = '获取会话列表失败'
    } finally {
      loading.value = false
    }
  }

  async function create(req: CreateSessionRequest): Promise<SessionDetail> {
    const session = await createSession(req)
    const detail: SessionDetail = { ...session, slaveDeviceIds: req.slaveDeviceIds }
    sessions.value.unshift(detail)
    return detail
  }

  async function close(id: number) {
    await closeSession(id)
    const s = sessions.value.find(s => s.id === id)
    if (s) s.status = 'closed'
  }

  function getDetail(id: number): SessionDetail | undefined {
    return sessions.value.find(s => s.id === id)
  }

  return { sessions, loading, error, fetchAll, create, close, getDetail }
})
```

- [ ] **Step 4: 运行测试确认全部通过**

```bash
npx vitest run src/stores/__tests__/useSessionStore.test.ts
```

预期：4 tests passed

- [ ] **Step 5: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/stores/useSessionStore.ts sync-frontend/src/stores/__tests__/useSessionStore.test.ts
git commit -m "feat: add useSessionStore with slaveDeviceIds extension and tests"
```

---

## Task 7: useSyncStore

**Files:**
- Create: `sync-frontend/src/stores/useSyncStore.ts`
- Create: `sync-frontend/src/stores/__tests__/useSyncStore.test.ts`

- [ ] **Step 1: 写失败测试**

```typescript
// src/stores/__tests__/useSyncStore.test.ts
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useSyncStore } from '../useSyncStore'
import * as devicesApi from '../../api/devices'
import type { SessionDetail, Device } from '../../types'

const mockSession: SessionDetail = {
  id: 1, name: '测试', masterDeviceId: 1, slaveDeviceIds: [2, 3],
  status: 'active', createdBy: 'admin', createdAt: '2026-05-19T00:00:00', closedAt: null
}

const onlineDevices: Device[] = [
  { id: 1, udid: 'a', model: 'A', brand: 'X', androidVersion: '13',
    resolutionW: 1080, resolutionH: 2400, agentId: 'ag1', status: 'online' },
  { id: 2, udid: 'b', model: 'B', brand: 'Y', androidVersion: '13',
    resolutionW: 1080, resolutionH: 2400, agentId: 'ag1', status: 'online' }
  // device 3 is absent = offline
]

describe('useSyncStore', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.useFakeTimers()
  })
  afterEach(() => { vi.useRealTimers() })

  it('loadSession 初始化所有设备为 online', () => {
    const store = useSyncStore()
    store.loadSession(mockSession)
    expect(store.deviceStatusMap[1]).toBe('online')
    expect(store.deviceStatusMap[2]).toBe('online')
    expect(store.deviceStatusMap[3]).toBe('online')
  })

  it('startPolling 5s 后更新设备离线状态', async () => {
    vi.spyOn(devicesApi, 'fetchDevices').mockResolvedValue(onlineDevices)
    const store = useSyncStore()
    store.loadSession(mockSession)
    store.startPolling()
    await vi.advanceTimersByTimeAsync(5000)
    expect(store.deviceStatusMap[1]).toBe('online')
    expect(store.deviceStatusMap[2]).toBe('online')
    expect(store.deviceStatusMap[3]).toBe('offline')
  })

  it('stopPolling 后不再更新状态', async () => {
    const fetchSpy = vi.spyOn(devicesApi, 'fetchDevices').mockResolvedValue(onlineDevices)
    const store = useSyncStore()
    store.loadSession(mockSession)
    store.startPolling()
    store.stopPolling()
    await vi.advanceTimersByTimeAsync(10000)
    expect(fetchSpy).not.toHaveBeenCalled()
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

```bash
npx vitest run src/stores/__tests__/useSyncStore.test.ts
```

预期：FAIL — `Cannot find module '../useSyncStore'`

- [ ] **Step 3: 实现 `src/stores/useSyncStore.ts`**

```typescript
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { fetchDevices } from '../api/devices'
import type { SessionDetail } from '../types'

export const useSyncStore = defineStore('sync', () => {
  const currentSession = ref<SessionDetail | null>(null)
  const deviceStatusMap = ref<Record<number, 'online' | 'offline'>>({})
  let pollTimer: ReturnType<typeof setInterval> | null = null

  function loadSession(session: SessionDetail) {
    currentSession.value = session
    const allIds = [session.masterDeviceId, ...session.slaveDeviceIds]
    allIds.forEach(id => { deviceStatusMap.value[id] = 'online' })
  }

  function startPolling() {
    stopPolling()
    pollTimer = setInterval(async () => {
      if (!currentSession.value) return
      try {
        const online = await fetchDevices()
        const onlineIds = new Set(online.map(d => d.id))
        const allIds = [currentSession.value.masterDeviceId, ...currentSession.value.slaveDeviceIds]
        allIds.forEach(id => {
          deviceStatusMap.value[id] = onlineIds.has(id) ? 'online' : 'offline'
        })
      } catch {
        // 保持上次已知状态
      }
    }, 5000)
  }

  function stopPolling() {
    if (pollTimer) {
      clearInterval(pollTimer)
      pollTimer = null
    }
  }

  return { currentSession, deviceStatusMap, loadSession, startPolling, stopPolling }
})
```

- [ ] **Step 4: 运行测试确认全部通过**

```bash
npx vitest run src/stores/__tests__/useSyncStore.test.ts
```

预期：3 tests passed

- [ ] **Step 5: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/stores/useSyncStore.ts sync-frontend/src/stores/__tests__/useSyncStore.test.ts
git commit -m "feat: add useSyncStore with polling-based offline detection and tests"
```

---

## Task 8: Router + App Shell

**Files:**
- Create: `sync-frontend/src/router/index.ts`
- Modify: `sync-frontend/src/main.ts`
- Modify: `sync-frontend/src/App.vue`

- [ ] **Step 1: 创建 `src/router/index.ts`**

```typescript
import { createRouter, createWebHistory } from 'vue-router'
import DevicesView from '../views/DevicesView.vue'
import SessionsView from '../views/SessionsView.vue'
import ConsoleView from '../views/ConsoleView.vue'

export default createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/devices' },
    { path: '/devices', component: DevicesView },
    { path: '/sessions', component: SessionsView },
    { path: '/console/:sessionId', component: ConsoleView }
  ]
})
```

- [ ] **Step 2: 先创建三个空的 View 占位（避免 router import 报错）**

```bash
mkdir -p ~/sync-platform/sync-frontend/src/views
```

创建 `src/views/DevicesView.vue`：

```vue
<template><div>设备管理</div></template>
```

创建 `src/views/SessionsView.vue`：

```vue
<template><div>会话列表</div></template>
```

创建 `src/views/ConsoleView.vue`：

```vue
<template><div>同步控制台</div></template>
```

- [ ] **Step 3: 覆写 `src/main.ts`**

```typescript
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import App from './App.vue'
import router from './router'

createApp(App)
  .use(createPinia())
  .use(router)
  .use(ElementPlus)
  .mount('#app')
```

- [ ] **Step 4: 覆写 `src/App.vue`**

```vue
<template>
  <el-container style="height: 100vh;">
    <el-aside width="180px" style="background: #1a1a2e; border-right: 1px solid #0f3460;">
      <div style="padding: 20px 16px; color: #a78bfa; font-weight: bold; font-size: 15px;">
        SyncPlatform
      </div>
      <el-menu
        :default-active="route.path"
        router
        background-color="#1a1a2e"
        text-color="#94a3b8"
        active-text-color="#a78bfa"
      >
        <el-menu-item index="/devices">设备管理</el-menu-item>
        <el-menu-item index="/sessions">会话列表</el-menu-item>
      </el-menu>
    </el-aside>
    <el-main style="background: #0f172a; padding: 24px;">
      <router-view />
    </el-main>
  </el-container>
</template>

<script setup lang="ts">
import { useRoute } from 'vue-router'
const route = useRoute()
</script>

<style>
* { box-sizing: border-box; }
body { margin: 0; background: #0f172a; }
</style>
```

- [ ] **Step 5: 验证应用正常启动并可导航**

```bash
cd ~/sync-platform/sync-frontend
npm run dev
```

浏览器打开 `http://localhost:5173`，应看到侧边导航 + 主内容区，点击「设备管理」和「会话列表」可切换。Ctrl+C 退出。

- [ ] **Step 6: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/router sync-frontend/src/main.ts sync-frontend/src/App.vue sync-frontend/src/views
git commit -m "feat: add router, App shell with sidebar navigation, and view placeholders"
```

---

## Task 9: DeviceCard 组件

**Files:**
- Create: `sync-frontend/src/components/DeviceCard.vue`

- [ ] **Step 1: 创建 `src/components/DeviceCard.vue`**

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
    <el-checkbox
      v-if="device.status === 'online'"
      :model-value="modelValue"
      @change="(v: boolean) => emit('update:modelValue', v)"
    />
    <span v-else class="offline-label">离线</span>
  </div>
</template>

<script setup lang="ts">
import type { Device } from '../types'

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
.offline-label { font-size: 11px; color: #ef4444; }
</style>
```

- [ ] **Step 2: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/components/DeviceCard.vue
git commit -m "feat: add DeviceCard component"
```

---

## Task 10: DevicesView

**Files:**
- Modify: `sync-frontend/src/views/DevicesView.vue`

- [ ] **Step 1: 覆写 `src/views/DevicesView.vue`**

```vue
<template>
  <div>
    <div class="toolbar">
      <el-input
        v-model="search"
        placeholder="搜索品牌 / 型号..."
        style="width: 220px;"
        clearable
      />
      <span class="online-count">
        在线: <strong>{{ onlineCount }}</strong> 台
      </span>
      <el-button
        type="primary"
        :disabled="selectedIds.length < 2"
        style="margin-left: auto;"
        @click="goCreateSession"
      >
        创建会话（已选 {{ selectedIds.length }} 台）
      </el-button>
    </div>

    <div v-if="deviceStore.loading" style="color: #94a3b8; padding: 24px;">加载中...</div>
    <el-alert v-if="deviceStore.error" :title="deviceStore.error" type="error" style="margin-bottom: 16px;" />

    <div class="device-grid">
      <DeviceCard
        v-for="device in filteredDevices"
        :key="device.id"
        :device="device"
        v-model="selectedMap[device.id]"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, reactive } from 'vue'
import { useRouter } from 'vue-router'
import { useDeviceStore } from '../stores/useDeviceStore'
import DeviceCard from '../components/DeviceCard.vue'

const router = useRouter()
const deviceStore = useDeviceStore()
const search = ref('')
const selectedMap = reactive<Record<number, boolean>>({})

onMounted(() => deviceStore.fetchAll())

const filteredDevices = computed(() =>
  deviceStore.devices.filter(d =>
    !search.value ||
    d.brand.toLowerCase().includes(search.value.toLowerCase()) ||
    d.model.toLowerCase().includes(search.value.toLowerCase())
  )
)

const onlineCount = computed(() => deviceStore.devices.filter(d => d.status === 'online').length)
const selectedIds = computed(() => Object.keys(selectedMap).filter(id => selectedMap[Number(id)]).map(Number))

function goCreateSession() {
  sessionStorage.setItem('prefillDeviceIds', JSON.stringify(selectedIds.value))
  router.push('/sessions')
}
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 20px;
}
.online-count { color: #94a3b8; font-size: 13px; }
.device-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 12px;
}
</style>
```

- [ ] **Step 2: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/views/DevicesView.vue
git commit -m "feat: implement DevicesView with search and multi-select"
```

---

## Task 11: SessionsView（含创建 Dialog）

**Files:**
- Modify: `sync-frontend/src/views/SessionsView.vue`

- [ ] **Step 1: 覆写 `src/views/SessionsView.vue`**

```vue
<template>
  <div>
    <div class="toolbar">
      <span style="color: #e2e8f0; font-size: 16px; font-weight: 600;">同步会话</span>
      <el-badge :value="activeCount" type="success" style="margin-left: 12px;" />
      <el-button type="primary" style="margin-left: auto;" @click="openDialog">+ 新建会话</el-button>
    </div>

    <el-alert v-if="sessionStore.error" :title="sessionStore.error" type="error" style="margin-bottom: 16px;" />

    <el-table :data="sessionStore.sessions" v-loading="sessionStore.loading" style="width: 100%;">
      <el-table-column prop="name" label="会话名" />
      <el-table-column label="主控设备">
        <template #default="{ row }">{{ deviceName(row.masterDeviceId) }}</template>
      </el-table-column>
      <el-table-column label="从设备">
        <template #default="{ row }">
          {{ row.slaveDeviceIds.slice(0, 2).map(deviceName).join(', ') }}
          <span v-if="row.slaveDeviceIds.length > 2" style="color: #64748b;">
            +{{ row.slaveDeviceIds.length - 2 }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.status === 'active' ? 'success' : 'info'">
            {{ row.status === 'active' ? '运行中' : '已关闭' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="160">
        <template #default="{ row }">
          <template v-if="row.status === 'active'">
            <el-button size="small" type="primary" @click="enterConsole(row.id)">进入</el-button>
            <el-button size="small" type="danger" @click="handleClose(row.id)">关闭</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>

    <!-- 创建会话 Dialog -->
    <el-dialog v-model="dialogVisible" title="新建会话" width="480px">
      <el-form :model="form" label-width="80px">
        <el-form-item label="会话名称">
          <el-input v-model="form.name" placeholder="请输入会话名称" />
        </el-form-item>
        <el-form-item label="主控设备">
          <el-select v-model="form.masterDeviceId" placeholder="选择主控设备" style="width: 100%;">
            <el-option
              v-for="d in onlineDevices"
              :key="d.id"
              :label="`${d.brand} ${d.model}`"
              :value="d.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="从设备">
          <el-select
            v-model="form.slaveDeviceIds"
            multiple
            placeholder="选择从设备（可多选）"
            style="width: 100%;"
          >
            <el-option
              v-for="d in slaveOptions"
              :key="d.id"
              :label="`${d.brand} ${d.model}`"
              :value="d.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="创建人">
          <el-input v-model="form.createdBy" placeholder="请输入创建人" />
        </el-form-item>
      </el-form>
      <el-alert v-if="createError" :title="createError" type="error" style="margin-top: 8px;" />
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="handleCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useDeviceStore } from '../stores/useDeviceStore'
import { useSessionStore } from '../stores/useSessionStore'

const router = useRouter()
const deviceStore = useDeviceStore()
const sessionStore = useSessionStore()

const dialogVisible = ref(false)
const creating = ref(false)
const createError = ref<string | null>(null)

const form = reactive({
  name: '',
  masterDeviceId: null as number | null,
  slaveDeviceIds: [] as number[],
  createdBy: ''
})

onMounted(async () => {
  await Promise.all([deviceStore.fetchAll(), sessionStore.fetchAll()])
  // 读取设备管理页预填的设备 ID
  const prefill = sessionStorage.getItem('prefillDeviceIds')
  if (prefill) {
    const ids: number[] = JSON.parse(prefill)
    sessionStorage.removeItem('prefillDeviceIds')
    if (ids.length >= 2) {
      form.masterDeviceId = ids[0]
      form.slaveDeviceIds = ids.slice(1)
      dialogVisible.value = true
    }
  }
})

const onlineDevices = computed(() => deviceStore.devices.filter(d => d.status === 'online'))
const slaveOptions = computed(() => onlineDevices.value.filter(d => d.id !== form.masterDeviceId))
const activeCount = computed(() => sessionStore.sessions.filter(s => s.status === 'active').length)

function deviceName(id: number): string {
  const d = deviceStore.devices.find(d => d.id === id)
  return d ? `${d.brand} ${d.model}` : `#${id}`
}

function openDialog() {
  form.name = ''
  form.masterDeviceId = null
  form.slaveDeviceIds = []
  form.createdBy = ''
  createError.value = null
  dialogVisible.value = true
}

async function handleCreate() {
  if (!form.name || !form.masterDeviceId || !form.slaveDeviceIds.length || !form.createdBy) {
    createError.value = '请填写所有必填字段'
    return
  }
  creating.value = true
  createError.value = null
  try {
    const session = await sessionStore.create({
      name: form.name,
      masterDeviceId: form.masterDeviceId,
      slaveDeviceIds: form.slaveDeviceIds,
      createdBy: form.createdBy
    })
    dialogVisible.value = false
    router.push(`/console/${session.id}`)
  } catch {
    createError.value = '创建会话失败，请重试'
  } finally {
    creating.value = false
  }
}

async function handleClose(id: number) {
  await sessionStore.close(id)
}

function enterConsole(id: number) {
  router.push(`/console/${id}`)
}
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  margin-bottom: 20px;
}
</style>
```

- [ ] **Step 2: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/views/SessionsView.vue
git commit -m "feat: implement SessionsView with create dialog and prefill from devices page"
```

---

## Task 12: DeviceScreen 组件（含坐标计算测试）

**Files:**
- Create: `sync-frontend/src/components/DeviceScreen.vue`
- Create: `sync-frontend/src/components/__tests__/DeviceScreen.test.ts`

- [ ] **Step 1: 写坐标计算的失败测试**

```typescript
// src/components/__tests__/DeviceScreen.test.ts
import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import DeviceScreen from '../DeviceScreen.vue'
import type { Device } from '../../types'

const mockDevice: Device = {
  id: 1, udid: 'abc', model: 'Note 12', brand: 'Xiaomi', androidVersion: '13',
  resolutionW: 1080, resolutionH: 2400, agentId: 'ag1', status: 'online'
}

describe('DeviceScreen', () => {
  it('主控设备点击时发出 tap 事件含相对坐标', async () => {
    const wrapper = mount(DeviceScreen, {
      props: { device: mockDevice, isMaster: true, status: 'online' }
    })
    const screenArea = wrapper.find('.screen-area')
    // 模拟 getBoundingClientRect 返回 200×400 的区域，左上角在 (0,0)
    vi.spyOn(screenArea.element, 'getBoundingClientRect').mockReturnValue({
      left: 0, top: 0, width: 200, height: 400,
      right: 200, bottom: 400, x: 0, y: 0, toJSON: () => {}
    } as DOMRect)
    await screenArea.trigger('click', { clientX: 100, clientY: 200 })
    expect(wrapper.emitted('tap')).toBeTruthy()
    const [x, y] = wrapper.emitted('tap')![0] as [number, number]
    expect(x).toBeCloseTo(0.5)
    expect(y).toBeCloseTo(0.5)
  })

  it('从设备点击时不发出 tap 事件', async () => {
    const wrapper = mount(DeviceScreen, {
      props: { device: mockDevice, isMaster: false, status: 'online' }
    })
    await wrapper.find('.screen-area').trigger('click')
    expect(wrapper.emitted('tap')).toBeFalsy()
  })

  it('离线时显示离线遮罩', () => {
    const wrapper = mount(DeviceScreen, {
      props: { device: mockDevice, isMaster: false, status: 'offline' }
    })
    expect(wrapper.find('.offline-mask').exists()).toBe(true)
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

```bash
npx vitest run src/components/__tests__/DeviceScreen.test.ts
```

预期：FAIL — `Cannot find module '../DeviceScreen.vue'`

- [ ] **Step 3: 实现 `src/components/DeviceScreen.vue`**

```vue
<template>
  <div class="device-screen" :class="{ master: isMaster }">
    <div class="header">
      <span class="label">
        <span v-if="isMaster" class="master-tag">MASTER</span>
        {{ device.brand }} {{ device.model }}
      </span>
      <span class="dot" :class="status" />
    </div>
    <div
      class="screen-area"
      :style="{ cursor: isMaster ? 'crosshair' : 'default' }"
      @click="onScreenClick"
    >
      <div v-if="status === 'offline'" class="offline-mask">设备离线</div>
      <div v-else class="placeholder">投屏画面</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import type { Device } from '../types'

const props = defineProps<{
  device: Device
  isMaster: boolean
  status: 'online' | 'offline'
}>()

const emit = defineEmits<{ tap: [x: number, y: number] }>()

function onScreenClick(e: MouseEvent) {
  if (!props.isMaster) return
  const rect = (e.currentTarget as HTMLElement).getBoundingClientRect()
  const x = (e.clientX - rect.left) / rect.width
  const y = (e.clientY - rect.top) / rect.height
  emit('tap', x, y)
}
</script>

<style scoped>
.device-screen {
  background: #0f172a;
  border: 1px solid #1e40af;
  border-radius: 8px;
  padding: 8px;
}
.device-screen.master { border-color: #e94560; border-width: 2px; }
.header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 6px;
  font-size: 11px;
  color: #94a3b8;
}
.master-tag {
  color: #e94560;
  font-weight: bold;
  margin-right: 4px;
}
.dot {
  width: 7px; height: 7px; border-radius: 50%;
}
.dot.online { background: #4ade80; }
.dot.offline { background: #ef4444; }
.screen-area {
  background: #111;
  min-height: 140px;
  border-radius: 4px;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
}
.offline-mask {
  position: absolute; inset: 0;
  background: rgba(127, 29, 29, 0.7);
  display: flex; align-items: center; justify-content: center;
  color: #fca5a5; font-size: 13px; border-radius: 4px;
}
.placeholder { color: #334155; font-size: 11px; }
</style>
```

- [ ] **Step 4: 运行测试确认全部通过**

```bash
npx vitest run src/components/__tests__/DeviceScreen.test.ts
```

预期：3 tests passed

- [ ] **Step 5: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/components/DeviceScreen.vue sync-frontend/src/components/__tests__/DeviceScreen.test.ts
git commit -m "feat: add DeviceScreen with tap coordinate calculation and tests"
```

---

## Task 13: SyncCanvas 组件

**Files:**
- Create: `sync-frontend/src/components/SyncCanvas.vue`

- [ ] **Step 1: 创建 `src/components/SyncCanvas.vue`**

```vue
<template>
  <div class="sync-canvas">
    <DeviceScreen
      v-for="item in deviceItems"
      :key="item.device.id"
      :device="item.device"
      :isMaster="item.device.id === masterDeviceId"
      :status="deviceStatusMap[item.device.id] ?? 'online'"
      @tap="(x, y) => emit('tap', x, y)"
    />
  </div>
</template>

<script setup lang="ts">
import DeviceScreen from './DeviceScreen.vue'
import type { Device } from '../types'

const props = defineProps<{
  devices: Device[]
  masterDeviceId: number
  deviceStatusMap: Record<number, 'online' | 'offline'>
}>()

const emit = defineEmits<{ tap: [x: number, y: number] }>()

// 主控排首位
const deviceItems = computed(() => {
  const master = props.devices.find(d => d.id === props.masterDeviceId)
  const slaves = props.devices.filter(d => d.id !== props.masterDeviceId)
  return master ? [master, ...slaves] : slaves
})
</script>

<script lang="ts">
import { computed } from 'vue'
</script>

<style scoped>
.sync-canvas {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 12px;
}
</style>
```

- [ ] **Step 2: 提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/components/SyncCanvas.vue
git commit -m "feat: add SyncCanvas multi-device grid component"
```

---

## Task 14: ConsoleView（完整控制台）

**Files:**
- Modify: `sync-frontend/src/views/ConsoleView.vue`

- [ ] **Step 1: 覆写 `src/views/ConsoleView.vue`**

```vue
<template>
  <div>
    <!-- 会话未找到时降级提示 -->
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
        <el-tag :type="wsTagType" style="margin-left: 12px;">{{ wsStatusLabel }}</el-tag>
        <span class="device-count">{{ allDevices.length }} 台设备</span>
        <el-button
          type="danger"
          size="small"
          style="margin-left: auto;"
          @click="handleCloseSession"
        >
          关闭会话
        </el-button>
      </div>

      <!-- 多屏画布 -->
      <SyncCanvas
        :devices="allDevices"
        :masterDeviceId="syncStore.currentSession.masterDeviceId"
        :deviceStatusMap="syncStore.deviceStatusMap"
        @tap="handleTap"
        style="margin-bottom: 16px;"
      />

      <!-- OCR 工具栏 -->
      <div class="ocr-toolbar">
        <span style="color: #a78bfa; font-size: 13px;">OCR 点击：</span>
        <el-input
          v-model="ocrText"
          placeholder="输入要点击的文字..."
          style="flex: 1;"
          clearable
        />
        <el-button
          type="primary"
          :loading="ocrLoading"
          @click="handleOcrClick"
        >
          识别并点击
        </el-button>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useDeviceStore } from '../stores/useDeviceStore'
import { useSessionStore } from '../stores/useSessionStore'
import { useSyncStore } from '../stores/useSyncStore'
import { useSyncWs } from '../composables/useSyncWs'
import { ocrClick } from '../api/ocr'
import SyncCanvas from '../components/SyncCanvas.vue'

const route = useRoute()
const router = useRouter()
const deviceStore = useDeviceStore()
const sessionStore = useSessionStore()
const syncStore = useSyncStore()
const { connect, disconnect, send, status: wsStatus } = useSyncWs()

const sessionId = route.params.sessionId as string
const ocrText = ref('')
const ocrLoading = ref(false)

const wsTagType = computed(() => {
  if (wsStatus.value === 'connected') return 'success'
  if (wsStatus.value === 'connecting') return 'warning'
  return 'danger'
})

const wsStatusLabel = computed(() => {
  const map: Record<string, string> = {
    connected: 'WS 已连接',
    connecting: '连接中...',
    disconnected: 'WS 已断开',
    error: 'WS 错误'
  }
  return map[wsStatus.value] ?? wsStatus.value
})

const allDevices = computed(() => {
  if (!syncStore.currentSession) return []
  const session = syncStore.currentSession
  const allIds = [session.masterDeviceId, ...session.slaveDeviceIds]
  return allIds.map(id => deviceStore.devices.find(d => d.id === id)).filter(Boolean) as typeof deviceStore.devices
})

onMounted(async () => {
  await deviceStore.fetchAll()
  const detail = sessionStore.getDetail(Number(sessionId))
  if (!detail) return  // 显示降级提示
  syncStore.loadSession(detail)
  syncStore.startPolling()
  connect(sessionId)
})

onUnmounted(() => {
  syncStore.stopPolling()
  disconnect()
})

function handleTap(x: number, y: number) {
  send({ sessionId, type: 'TAP', x, y, ts: Date.now() })
}

async function handleOcrClick() {
  if (!ocrText.value.trim()) return
  ocrLoading.value = true
  try {
    // 当前投屏流未接入时传空白图片，后续流接入后替换为 canvas.toDataURL()
    const result = await ocrClick('', ocrText.value.trim())
    if (result.found) {
      send({ sessionId, type: 'TAP', x: result.x, y: result.y, ts: Date.now() })
      ElMessage.success(`已点击「${ocrText.value}」`)
    } else {
      ElMessage.warning(`未找到文字「${ocrText.value}」`)
    }
  } catch {
    ElMessage.error('OCR 识别失败')
  } finally {
    ocrLoading.value = false
  }
}

async function handleCloseSession() {
  await sessionStore.close(Number(sessionId))
  router.push('/sessions')
}
</script>

<style scoped>
.status-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 20px;
  padding: 12px 16px;
  background: #0f172a;
  border: 1px solid #1e293b;
  border-radius: 8px;
}
.session-name { color: #a78bfa; font-weight: 600; font-size: 15px; }
.device-count { color: #64748b; font-size: 13px; }
.ocr-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  background: #0f172a;
  border: 1px solid #1e293b;
  border-radius: 8px;
}
</style>
```

- [ ] **Step 2: 修复 SyncCanvas 中 `computed` 导入方式**

打开 `src/components/SyncCanvas.vue`，将两个 `<script>` 块合并为一个（Vite 会警告多个 script 块）：

```vue
<script setup lang="ts">
import { computed } from 'vue'
import DeviceScreen from './DeviceScreen.vue'
import type { Device } from '../types'

const props = defineProps<{
  devices: Device[]
  masterDeviceId: number
  deviceStatusMap: Record<number, 'online' | 'offline'>
}>()

const emit = defineEmits<{ tap: [x: number, y: number] }>()

const deviceItems = computed(() => {
  const master = props.devices.find(d => d.id === props.masterDeviceId)
  const slaves = props.devices.filter(d => d.id !== props.masterDeviceId)
  return master ? [master, ...slaves] : slaves
})
</script>
```

- [ ] **Step 3: 运行全量测试确认无回归**

```bash
cd ~/sync-platform/sync-frontend
npx vitest run
```

预期：所有测试通过（约 15 条）。

- [ ] **Step 4: 启动开发服务器做端到端验证**

```bash
npm run dev
```

手动验证流程：
1. 打开 `http://localhost:5173`，确认侧边导航正常
2. 「设备管理」页加载设备列表（后端需运行，否则显示错误提示即可）
3. 勾选 ≥2 台设备，点「创建会话」，确认跳转到会话列表并弹出预填 Dialog
4. 「会话列表」页创建一个会话，确认跳转控制台
5. 控制台页展示多屏网格，顶部 WS 状态徽章

Ctrl+C 退出。

- [ ] **Step 5: 最终提交**

```bash
cd ~/sync-platform
git add sync-frontend/src/views/ConsoleView.vue sync-frontend/src/components/SyncCanvas.vue
git commit -m "feat: implement ConsoleView with WS sync, offline detection, and OCR toolbar"
```

---

## 自检结果

| Spec 章节 | 对应 Task |
|-----------|----------|
| 目录结构 | Task 1-14 整体 |
| 路由 | Task 8 |
| useDeviceStore | Task 5 |
| useSessionStore + slaveDeviceIds | Task 6 |
| useSyncStore + 离线检测 | Task 7 |
| useSyncWs + 重连 | Task 4 |
| 设备管理页 | Task 9-10 |
| 会话列表页 + 创建 Dialog | Task 11 |
| 同步控制台 + 坐标计算 | Task 12-14 |
| 从设备 ID 硬刷新降级 | Task 14 Step 1 (`el-result` 提示) |
| 投屏流占位 | Task 12 (`DeviceScreen` `.placeholder`) |
| 错误处理 | 各 View 中 `el-alert` / `ElMessage` |
| Vite 代理 | Task 1 Step 4 |

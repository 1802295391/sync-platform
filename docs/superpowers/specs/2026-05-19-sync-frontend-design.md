# 多机同步云真机平台 — Vue3 前端设计文档

**日期：** 2026-05-19
**项目：** sync-platform / sync-frontend
**技术栈：** Vue3 + Element Plus + Vite + Pinia
**后端：** Spring Boot，运行在 localhost:8080

---

## 1. 背景与目标

后端控制平面已完成，提供设备管理、会话管理、WebSocket 同步指令分发和 OCR 点击接口。前端需要提供三个页面供用户操作：设备管理、会话列表、同步控制台。

核心工作流：在设备管理页查看在线设备 → 到会话列表页创建同步会话（指定主控和从设备）→ 进入同步控制台，点击主控设备投屏区发出操控指令，后端将指令广播给所有从设备执行。

---

## 2. 后端接口总览

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/devices` | 返回在线设备列表 |
| GET | `/api/devices/{udid}/stream-url` | 返回设备流地址（`ws://host:port`）|
| GET | `/api/sessions` | 返回活跃会话列表 |
| POST | `/api/sessions` | 创建会话 `{name, masterDeviceId, slaveDeviceIds[], createdBy}` |
| POST | `/api/sessions/{id}/close` | 关闭会话 |
| POST | `/api/ocr/click` | OCR 文字点击 `{image(base64), text}` → `{found, x, y}` |
| WS | `ws://localhost:8080/ws/sync` | 发送操控指令 |

**设备实体字段：** `id, udid, model, brand, androidVersion, resolutionW, resolutionH, agentId, status`
**会话实体字段：** `id, name, masterDeviceId, status, createdBy, createdAt, closedAt`
**WS 消息格式（ActionMessage）：**

```typescript
interface ActionMessage {
  sessionId: string
  type: 'TAP' | 'SWIPE' | 'LONG_PRESS' | 'KEY_EVENT' | 'INPUT_EVENT' | 'UNLOCK'
  x: number        // 相对坐标 0~1
  y: number
  x2?: number      // SWIPE 终点
  y2?: number
  duration?: number
  text?: string    // INPUT_EVENT
  keyCode?: number // KEY_EVENT
  ts: number
}
```

**后端分发逻辑：** `DispatchService.dispatch()` 只向会话的**从设备**广播指令，主控不接收。前端点击主控投屏区 → 发一条 WS 消息 → 后端自动分发给所有从设备。

---

## 3. 架构方案

**选型：Pinia + Composable 分层**（无额外运行时依赖）

- 三个 Pinia Store 按职责分离，不互相耦合
- WebSocket 封装为独立 composable，组件按需 import
- HTTP 请求集中在 `api/` 层，Store 调用 api 函数而不直接使用 axios

---

## 4. 目录结构

```
sync-frontend/
└── src/
    ├── api/
    │   ├── devices.ts       # GET /api/devices, GET /api/devices/{udid}/stream-url
    │   ├── sessions.ts      # GET/POST /api/sessions, POST /api/sessions/{id}/close
    │   └── ocr.ts           # POST /api/ocr/click
    ├── composables/
    │   └── useSyncWs.ts     # WebSocket 封装
    ├── stores/
    │   ├── useDeviceStore.ts
    │   ├── useSessionStore.ts
    │   └── useSyncStore.ts
    ├── components/
    │   ├── DeviceCard.vue   # 设备卡片（含勾选）
    │   ├── SessionCard.vue  # 会话列表行
    │   ├── DeviceScreen.vue # 单设备投屏区
    │   └── SyncCanvas.vue   # 多屏网格容器
    ├── views/
    │   ├── DevicesView.vue  # /devices
    │   ├── SessionsView.vue # /sessions
    │   └── ConsoleView.vue  # /console/:sessionId
    ├── router/
    │   └── index.ts
    └── App.vue              # 侧边导航 + <router-view>
```

---

## 5. 路由

| 路径 | 组件 | 说明 |
|------|------|------|
| `/` | redirect → `/devices` | 默认跳转 |
| `/devices` | DevicesView | 设备管理 |
| `/sessions` | SessionsView | 会话列表 |
| `/console/:sessionId` | ConsoleView | 同步控制台 |

---

## 6. Store 设计

### useDeviceStore

```typescript
state: {
  devices: Device[]        // 在线设备列表
  loading: boolean
}
actions:
  fetchDevices()           // GET /api/devices，更新 devices
```

### useSessionStore

```typescript
state: {
  sessions: SyncSession[]
  loading: boolean
}
actions:
  fetchSessions()          // GET /api/sessions
  createSession(req)       // POST /api/sessions → 返回新会话
  closeSession(id)         // POST /api/sessions/{id}/close
```

### useSyncStore

```typescript
state: {
  currentSession: SyncSession | null
  deviceStatusMap: Record<number, 'online' | 'offline'>
  pollTimer: number | null
}
actions:
  loadSession(sessionId)   // 载入会话信息
  startPolling()           // 5s 轮询 /api/devices，更新 deviceStatusMap
  stopPolling()            // 清理定时器
```

---

## 7. useSyncWs Composable

```typescript
// 对外接口
const { connect, disconnect, send, status } = useSyncWs()

// status: 'disconnected' | 'connecting' | 'connected' | 'error'

connect(sessionId: string)
// 连接 ws://localhost:8080/ws/sync
// 失败自动重连，最多 3 次，间隔 1s / 2s / 4s（指数退避）
// onUnmounted 自动调用 disconnect

disconnect()
// 主动断开，清理重连定时器

send(action: ActionMessage)
// status !== 'connected' 时静默丢弃并打 console.warn
```

---

## 8. 页面详细设计

### 8.1 设备管理页（DevicesView）

- 顶部工具栏：搜索框（按品牌/型号过滤）、在线设备计数、「创建会话」按钮
- 主体：`DeviceCard` 网格（4列），每张卡片展示：品牌、型号、Android 版本、分辨率、UDID、在线/离线状态点
- 离线设备卡片置灰，禁止勾选
- 勾选至少 2 台在线设备后，「创建会话」按钮激活
- 点击「创建会话」：将选中设备 ID 存入 `sessionStorage`，跳转 `/sessions`，会话列表页读取并预填弹窗

### 8.2 会话列表页（SessionsView）

- 顶部：「+ 新建会话」按钮（带 Element Plus Badge 显示活跃会话数）
- 主体：`el-table`，列：会话名、主控设备、从设备列表（折叠显示 +N）、状态标签、操作列
- 状态标签：`运行中`（绿）/ `已关闭`（灰）
- 操作列：运行中会话显示「进入」（跳转控制台）和「关闭」按钮；已关闭会话无操作
- **新建会话 Dialog** 字段：
  - 会话名称（必填，el-input）
  - 主控设备（必填，el-select，来自 DeviceStore 在线设备）
  - 从设备（必填，el-select multiple，自动排除已选主控，可选 1~N 台）
  - 创建人（必填，el-input）
  - 提交：POST /api/sessions → 成功后关闭弹窗，router.push(`/console/${session.id}`)
- 页面挂载时若 `sessionStorage` 有预填设备，自动打开 Dialog 并填入

### 8.3 同步控制台（ConsoleView）

**顶部状态栏：**
- 会话名称、WS 连接状态徽章（已连接/连接中/断开）、设备总数、「关闭会话」按钮

**SyncCanvas 多屏网格：**
- 布局：CSS Grid 自适应列数（3-5 台时 `repeat(auto-fill, minmax(240px, 1fr))`）
- 每个 `DeviceScreen` 展示：设备名（品牌+型号）、在线状态点、投屏区占位（待流接入）、离线遮罩
- 主控设备：红色边框 + `MASTER` 标签，绑定 `@click` 事件
- 从设备：蓝色边框，只展示不接受点击

**点击操控逻辑（DeviceScreen，仅主控）：**
```
click(e) →
  rect = el.getBoundingClientRect()
  x = (e.clientX - rect.left) / rect.width   // 相对坐标 0~1
  y = (e.clientY - rect.top)  / rect.height
  send({ sessionId, type: 'TAP', x, y, ts: Date.now() })
```

**设备离线检测：**
- `onMounted` 启动 `setInterval`，每 5s 调用 `fetchDevices()`
- 对比当前会话的 `masterDeviceId + slaveDeviceIds` 与在线列表
- 更新 `useSyncStore.deviceStatusMap`，`DeviceScreen` 通过 `props.status` 渲染离线遮罩
- `onUnmounted` 调用 `stopPolling()` 清理定时器

**OCR 工具栏（底部）：**
- 文字输入框 + 「识别并点击」按钮
- 点击：截取主控投屏区当前画面（canvas `toDataURL`，后续流接入后实现），转 base64
- POST `/api/ocr/click` `{image, text}` → 返回 `{found, x, y}`
- found=true：构造 TAP ActionMessage 发送；found=false：`el-message` 提示未找到文字

---

## 9. 从设备 ID 的获取问题

**背景：** `GET /api/sessions` 返回的 `SyncSession` 实体只有 `masterDeviceId`，没有 `slaveDeviceIds`。后端 `SessionService.getSlaveDeviceIds()` 存在但未对外暴露 HTTP 接口。控制台渲染网格必须知道从设备列表。

**方案：** 创建会话时 `useSessionStore.createSession()` 将请求体中的 `slaveDeviceIds` 连同返回的 `SyncSession` 一起存入 store（扩展为 `SessionDetail` 类型）。用户通过正常流程进入控制台时 store 有数据。

```typescript
// useSessionStore 中扩展类型
interface SessionDetail extends SyncSession {
  slaveDeviceIds: number[]
}
state: {
  sessions: SessionDetail[]
  currentDetail: SessionDetail | null
}
```

**硬刷新降级：** 用户直接访问 `/console/:sessionId` 或刷新页面时 store 为空。`ConsoleView` 检测到 `currentDetail` 为空时展示提示「请从会话列表重新进入」并提供跳转链接，不静默失败。

**长期方案（可选后端改动）：** 增加 `GET /api/sessions/{id}` 返回包含 `slaveDeviceIds` 的完整会话详情，彻底解决刷新问题。当前版本不依赖此接口。

---

## 10. 投屏流接入（待定）

`/api/devices/{udid}/stream-url` 返回 `ws://agentHost:streamPort`。Agent 推送的帧格式尚未确认（可能为 base64 JPEG 文本帧或二进制帧）。

当前实现：`DeviceScreen` 预留 `streamUrl` prop，内部封装 `connectStream(url)` 方法，流格式确认后在此处实现，不影响其他组件。

---

## 11. 错误处理

| 场景 | 处理方式 |
|------|---------|
| `/api/devices` 请求失败 | `el-message` 错误提示，保留上次数据 |
| 创建会话失败 | Dialog 内展示错误信息，不关闭弹窗 |
| WS 连接失败（重连耗尽） | 顶部状态栏标红，`el-alert` 提示刷新 |
| OCR 未找到文字 | `el-message` 警告提示 |
| 进入不存在的 sessionId | 重定向 `/sessions` |

---

## 12. 开发配置

Vite 开发代理（`vite.config.ts`）：

```typescript
server: {
  proxy: {
    '/api': 'http://localhost:8080',
    '/ws':  { target: 'ws://localhost:8080', ws: true }
  }
}
```

所有 API 请求通过 axios baseURL `/api` 发出，WebSocket 连接到 `/ws/sync`（经 Vite 代理转发）。

# 群控功能设计文档

Date: 2026-05-29
Status: Approved

---

## 1. 背景与目标

用户在 Web 端选定一台 Master 设备，在其 scrcpy 实时画面上进行手势操作（点击、滑动、长按、键盘输入），操作同步广播到所有 Slave 设备，实现多设备群控。

参考产品方向：货拉拉云真机多机同步平台（多设备并行测试）。

---

## 2. 整体架构

```
ConsoleView (Vue3)
├── MasterScreen.vue          ← scrcpy 实时流 + 手势捕获
│     useScrcpy(udid)
│     useGesture → emit gesture(ActionMessage partial)
│
├── SlaveScreen.vue × N       ← scrcpy 实时流，只看不操作
│     useScrcpy(udid)
│
├── AddSlaveDialog.vue         ← 运行时追加从设备
│
└── useSyncWs                  ← WebSocket /ws/sync
      send(ActionMessage)

ActionMessage ──WS /ws/sync──▶ SyncWsHandler
                                └── DirectDispatchService.dispatch(sessionId, action)
                                      ├── CommandPusher → Sonic Agent → Master 设备
                                      ├── CommandPusher → Sonic Agent → Slave1 设备
                                      └── CommandPusher → Sonic Agent → SlaveN 设备
```

---

## 3. 页面布局

```
┌─────────────────────────────────────────────────────────┐
│  [会话名]  [WS状态标签]  [N 台设备]         [关闭会话]   │
├───────────────────┬─────────────────────────────────────┤
│                   │  [slave1]  [slave2]  …  [+ 添加]    │
│   MASTER          │                                      │
│   固定左侧         │  右侧区域可横向滚动，flex-wrap        │
│   scrcpy流         │  每格固定宽度，高度按设备比例         │
│   crosshair 光标   │  只渲染流，无手势捕获                │
│                   │                                      │
├───────────────────┴─────────────────────────────────────┤
│  [文本输入框 ————————————————] [发送]  [返回键] [Home键]  │
└─────────────────────────────────────────────────────────┘
```

- 左侧 MasterScreen：固定宽度（~360px），高度按设备分辨率比例自适应
- 右侧 SlaveScreen 网格：固定列宽（~220px），可横向/纵向滚动
- 底部工具栏：文本输入 → INPUT_EVENT；快捷键按钮 → KEY_EVENT

---

## 4. 手势捕获（`useGesture.ts`）

新建 `sync-frontend/src/composables/useGesture.ts`，挂载在 MasterScreen 的 canvas 上。

### 状态机

```
mousedown/touchstart
  → 记录起点 (x0, y0, t0)
  → 启动长按计时器 (500ms)

mousemove/touchmove
  → 若 |Δx| > 10px 或 |Δy| > 10px：取消长按计时器，标记 isSwipe=true

mouseup/touchend
  → isSwipe=true          → emit SWIPE (x,y → x2,y2, duration=t1-t0)
  → 长按计时器已触发       → emit LONG_PRESS (x,y, duration=500)
  → 其他                  → emit TAP (x,y)
```

### 坐标系

所有坐标输出为 **0~1 归一化相对值**（相对于 canvas 宽高），由后端 CommandPusher 换算为绝对像素。

### emit 类型

```ts
type GestureEvent =
  | { type: 'TAP';        x: number; y: number }
  | { type: 'SWIPE';      x: number; y: number; x2: number; y2: number; duration: number }
  | { type: 'LONG_PRESS'; x: number; y: number; duration: number }
```

---

## 5. 新增前端组件

### 5.1 `MasterScreen.vue`

- Props: `udid: string`
- 内部使用 `useScrcpy()`，`onMounted` 连接，`onUnmounted` 断开
- 内部使用 `useGesture()`，挂载到 canvas
- Emit: `gesture(partial: Omit<ActionMessage, 'sessionId' | 'ts'>)`
- 连接中 / 错误时显示 overlay（与现有 StreamView 样式一致）

### 5.2 `SlaveScreen.vue`

- Props: `udid: string`, `device: Device`
- 内部使用 `useScrcpy()`，`onMounted` 连接，`onUnmounted` 断开
- 无手势捕获，cursor: default
- 显示设备名 + 在线状态点
- Emit: `remove(udid: string)` — 右上角移除按钮

### 5.3 `AddSlaveDialog.vue`

- 弹窗：列出所有 `status=online` 且不在当前会话中的设备
- 多选确认 → `POST /api/sessions/{id}/slaves { deviceIds: number[] }`
- 成功后 ConsoleView 追加新 SlaveScreen

---

## 6. ConsoleView 重构

### 数据流

```ts
// 手势入口（统一入口）
function sendAction(partial: Omit<ActionMessage, 'sessionId' | 'ts'>) {
  syncWs.send({ ...partial, sessionId, ts: Date.now() })
}

// 键盘输入
function sendText(text: string) {
  sendAction({ type: 'INPUT_EVENT', text, x: 0, y: 0 })
}

// 快捷键
function sendKey(keyCode: number) {
  sendAction({ type: 'KEY_EVENT', keyCode, x: 0, y: 0 })
}
```

### 从设备动态管理

- `slaveUdids: string[]` — 响应式列表，驱动 `v-for SlaveScreen`
- 追加：AddSlaveDialog 成功回调 → push 新 udid
- 移除：SlaveScreen emit remove → splice

---

## 7. 后端改动

### 7.1 `DirectDispatchService`（修改）

当前实现只转发给 slave 设备，需补充 master 设备：

```java
public void dispatch(Long sessionId, ActionMessage action) {
    SyncSession session = sessionService.findById(sessionId).orElse(null);
    if (session == null) return;

    List<Long> deviceIds = new ArrayList<>(sessionService.getSlaveDeviceIds(sessionId));
    deviceIds.add(session.getMasterDeviceId());   // master 也执行

    for (Long deviceId : deviceIds) {
        deviceService.findById(deviceId).ifPresent(device -> push(device, action));
    }
}
```

### 7.2 `SessionController`（新增接口）

```
POST /api/sessions/{id}/slaves
Body: { "deviceIds": [4, 5] }
Response: 200 OK
```

### 7.3 `SessionService`（新增方法）

```java
@Transactional
public void addSlaves(Long sessionId, List<Long> deviceIds) {
    for (Long deviceId : deviceIds) {
        SessionSlave slave = new SessionSlave(new SessionSlaveId(sessionId, deviceId));
        sessionSlaveRepository.save(slave);
    }
    // 更新 Redis 缓存
    deviceIds.forEach(id ->
        redisTemplate.opsForSet().add("session:" + sessionId + ":devices", id.toString()));
}
```

---

## 8. 完整指令转发链（验证）

| 手势 | ActionMessage.type | CommandPusher Sonic JSON |
|---|---|---|
| 点击 | TAP | `{"type":"debug","detail":"tap","point":"x,y"}` |
| 滑动 | SWIPE | `{"type":"debug","detail":"swipe","pointA":"x,y","pointB":"x2,y2","duration":N}` |
| 长按 | LONG_PRESS | `{"type":"debug","detail":"longPress","point":"x,y","duration":N}` |
| 键盘 | KEY_EVENT | `{"type":"debug","detail":"keyEvent","keyCode":N}` |
| 文本输入 | INPUT_EVENT | `{"type":"debug","detail":"input","text":"..."}` |

所有类型在 `CommandPusher.buildSonicCommand()` 已实现，零改动。

---

## 9. 错误处理

| 场景 | 处理 |
|---|---|
| scrcpy 流断开 | Screen 组件显示"连接中…"overlay，不自动重连 |
| `/ws/sync` 断开 | `useSyncWs` 重试3次，超限后顶部状态栏变红，手势静默丢弃 |
| 追加设备 API 失败 | AddSlaveDialog 显示 ElMessage.error，不更新列表 |
| 设备离线 | SlaveScreen 显示离线遮罩，scrcpy 连接自然失败显示 overlay |
| Master 设备离线 | MasterScreen 显示错误 overlay，手势仍可发送但 CommandPusher 会 warn 并跳过 |

---

## 10. 文件清单

### 新增

| 文件 | 说明 |
|---|---|
| `sync-frontend/src/composables/useGesture.ts` | 手势状态机 |
| `sync-frontend/src/components/MasterScreen.vue` | 主设备屏幕（流+手势） |
| `sync-frontend/src/components/SlaveScreen.vue` | 从设备屏幕（流只读） |
| `sync-frontend/src/components/AddSlaveDialog.vue` | 追加从设备弹窗 |

### 修改

| 文件 | 说明 |
|---|---|
| `sync-frontend/src/views/ConsoleView.vue` | 重构为左主右从布局，补全手势发送 |
| `sync-api/.../service/DirectDispatchService.java` | dispatch 补充 master 设备 |
| `sync-api/.../controller/SessionController.java` | 新增 POST /api/sessions/{id}/slaves |
| `sync-core/.../service/SessionService.java` | 新增 addSlaves() 方法 |

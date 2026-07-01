# sync-platform — Project Context for Claude

## 项目简介

移动设备远程控制平台，对接 Sonic Agent（开源 Android/iOS 测试框架的设备桥接组件）。
用户通过 Web 前端查看设备列表、推流画面、发送控制指令。

## 模块结构

```
sync-common/     公共协议类（AgentMessage、ActionMessage、AgentIdProvider 接口）
sync-gateway/    Netty WebSocket 网关（被 sync-api 依赖，不独立运行）
sync-core/       JPA 实体 + Repository + Service（被 sync-api 依赖）
sync-api/        Spring Boot 主服务  HTTP:8080  Netty WS:9090
sync-frontend/   Vue3 前端  Vite  port:5173
```

外部依赖（Docker）：
- MySQL 8.0    → localhost:3307  db=sync_platform  user=root  pwd=sync123
- Redis 7.2    → localhost:6379
- RabbitMQ     → localhost:5672

## Sonic Agent 对接要点

Sonic Agent 连接地址：`ws://127.0.0.1:9090/server/websockets/agent/local-agent-001`

握手流程：
1. Agent 建立 WS 连接后，**服务端先发** auth JSON
2. Auth 响应格式（必须包含这四个整数字段，否则 Agent NPE）：
   ```json
   {"msg":"auth","result":"pass","id":1,"highTemp":45,"highTempTime":30,"remoteTimeout":1800}
   ```
3. Agent 回复 agentInfo，再发 deviceDetail（每台设备一条）
4. deviceDetail 是**平铺的 JSON**（无嵌套 device 对象），字段：
   `udId`, `size`, `name`, `model`, `version`, `platform`, `manufacturer`, `status`
5. Sonic 设备状态值：`ONLINE` / `OFFLINE` / `UNAUTHORIZED` / `DISCONNECTED`
   - 只有 `ONLINE` 才更新硬件信息并写 `status=online` 到 DB

WebSocket 路由配置：
- 使用 `WebSocketServerProtocolConfig.newBuilder().checkStartsWith(true)` 做前缀匹配
- 不能用 `new WebSocketServerProtocolHandler(path, null, true)`（第三个参数是 allowExtensions，不是 checkStartsWith）

## 关键设计决策

- `AgentIdProvider` 接口放在 `sync-common`，实现在 `sync-api`，注入到 `sync-gateway` 的 `AgentWsHandler`（`@Autowired(required=false)`），让 gateway 能拿到 DB 中的 agent 数值 id 而无需依赖 sync-core
- `DeviceService.syncDevice()` 根据 Sonic status 决定是否更新硬件字段
- Redis key `device:status:{udid}` 存 agentKey，TTL 30s（心跳续期）
- Redis key `device:stream:{udid}` 存推流 WebSocket URL

## 当前开发状态（截至 2026-06-10）

已完成：
- [x] Sonic Agent ↔ 网关 WS 握手（auth / agentInfo / deviceDetail / ping-pong）
- [x] 设备注册/更新到 MySQL（`devices` 表）
- [x] Redis 在线状态缓存
- [x] 设备下线时批量标记 offline（Agent 断开时触发）
- [x] 单元测试通过（DeviceServiceTest）
- [x] 前端设备列表页 + 设备卡片（GET /api/devices）
- [x] H.264 视频推流（scrcpy 2.7，直连 sync-api，绕过 Sonic Agent）
- [x] **远程控制指令下发**（通过 ADB 直接执行，绕过 Sonic Agent）
  - TOUCH_DOWN/MOVE/UP 实时触摸（sendevent 或 fallback 到 input tap/swipe）
  - TAP、SWIPE、LONG_PRESS、KEY_EVENT、INPUT_EVENT
  - DirectDispatchService: 多设备同步分发
- [x] **多设备同步会话**
  - SyncSession: 主控设备 + 从设备
  - 实时同步: 主控操作通过 WebSocket 分发到所有从设备
  - SessionController: REST API（创建/关闭会话，添加从设备）
  - 前端 SessionsView、ConsoleView
- [x] **脚本录制与回放**
  - 录制: 在 ConsoleView 中录制操作步骤（TAP_TEXT/TAP_IMAGE/SWIPE/KEY_EVENT/LONG_PRESS/INPUT_EVENT/WAIT/ASSERT）
  - 回放: ReplayService 异步执行，支持多轮重复（1-100 次）
  - 步骤类型:
    - TAP_TEXT: OCR 文字识别点击（3 次重试）
    - TAP_IMAGE: SIFT 模板匹配点击
    - SWIPE: 滑动操作
    - KEY_EVENT: 按键（返回、Home 等）
    - LONG_PRESS: 长按
    - INPUT_EVENT: 文本输入
    - WAIT: 等待指定时间
    - ASSERT: 页面文字断言（OCR 全图扫描）
  - 任务管理: listTasks、getTask、stopTask、getReport
  - 实时日志: SSE 流推送步骤执行事件
  - 截图对比: 回放前后截图，点击坐标标注
  - 前端 RecordView、ReplayView
- [x] **OCR 服务集成**
  - OcrProxyService: 代理 Python OCR 服务（localhost:8000）
  - clickByText: 文字识别 + 点击坐标
  - nearestText: 最近文字识别
  - scanAll: 全图文字扫描
  - findTemplate: SIFT 模板匹配
  - OcrController: REST API
- [x] **ADB 设备扫描**
  - AdbDeviceScanner: 启动时自动扫描本地 ADB 设备
  - 通过 adb shell getprop 查询设备信息（model、brand、version、resolution）
  - 不依赖 Sonic Agent，独立注册设备
- [x] **实时触摸控制**
  - useGesture: 鼠标事件 → TOUCH_DOWN/MOVE/UP（30fps 节流）
  - useSyncWs: WebSocket 连接 /ws/sync
  - SyncWsHandler: 接收 ActionMessage 并分发
  - AdbCommandExecutor: 持久化 ADB shell 进程，sendevent 实时触摸

已接入设备：
- udid=ARMR024115007923  model=PGT-AN20  brand=HONOR  android 16  1312x2848

待开发（建议下一步）：
- [ ] 多 Agent 支持（当前仅 local-agent-001，代码已支持多 Agent 但未经测试）
- [ ] iOS 设备支持（ActionMessage.platform=2 已定义，ADB 命令需替换为 ios-deploy 或 WebDriverAgent）
- [ ] 回放脚本编辑器（当前仅支持录制，无 UI 编辑步骤）
- [ ] 回放失败重试策略（当前失败即停止，可配置跳过或重试）

## 推流架构（scrcpy 2.7 直连）

### 背景
Sonic Agent 内置 scrcpy 1.23 与 minicap，均不兼容 Android 16（API 36）：
- scrcpy 1.23：`SurfaceControl.createDisplay(String, boolean)` 方法签名已变更
- minicap：Honor Android 16 设备不支持

### 方案
绕过 Sonic Agent 的推流端点，在 sync-api 内直接运行 scrcpy 2.7。

### 推流流程
1. 前端请求 `GET /api/devices/{id}/stream-info` → 返回 `wsUrl=ws://localhost:8080/ws/scrcpy/{udid}`
2. 前端连接 `ws://localhost:8080/ws/scrcpy/{udid}`
3. `ScrcpyStreamHandler` 处理：
   - 推送 `scrcpy-server-v2.7.jar`（内嵌 classpath）到设备 `/data/local/tmp/scrcpy-server.jar`
   - 启动 scrcpy：`CLASSPATH=... app_process / com.genymobile.scrcpy.Server 2.7 tunnel_forward=true audio=false control=false max_size=720 max_fps=15`
   - ADB forward：`adb forward tcp:{port} localabstract:scrcpy`
   - 读取 65 字节 scrcpy metadata header（跳过）
   - 发送 JSON size 消息：`{"msg":"size","width":"1312","height":"2848"}`
   - 持续转发 H.264 NAL units（Annex B）到 WebSocket

### 关键参数
- `audio=false control=false`：禁用音频/控制通道，仅保留视频 socket（否则 scrcpy 2.x 会等待额外连接）
- `tunnel_forward=true`：通过 ADB forward 建立 TCP 隧道
- scrcpy 2.x 首先发送 65 字节 metadata header，需跳过后才是 H.264 数据

### 相关文件
- `sync-api/src/main/java/com/sync/api/ws/ScrcpyStreamHandler.java`
- `sync-api/src/main/resources/scrcpy-server-v2.7.jar`（71200 bytes，来自 scrcpy GitHub Releases v2.7）
- `sync-core/src/main/java/com/sync/core/service/DeviceService.java` — `getStreamInfo()` 返回 scrcpy WS URL
- `sync-frontend/src/composables/useScrcpy.ts` — 前端 H.264 WebCodec 解码器

## 数据库关键表

```sql
-- agents 表（已有数据，无需重建）
id=1  agent_id=local-agent-001  host=127.0.0.1  port=7777

-- devices 表（自动注册）
udid, model, brand, android_version, resolution_w, resolution_h, platform, status, agent_id

-- sync_sessions 表（同步会话）
id, name, master_device_id, status, created_by, created_at, closed_at

-- session_slaves 表（会话从设备关系，复合主键）
session_id, device_id

-- replay_scripts 表（回放脚本）
id, name, device_udid, created_at

-- replay_steps 表（脚本步骤）
id, script_id, step_order, type, text_target, image_tpl, hint_x, hint_y, x2, y2, duration_ms, key_code, input_text, assert_texts

-- replay_runs 表（回放执行记录）
id, run_id, script_id, script_name, target_udid, repeat_count, status, passed_rounds, failed_rounds, started_at, finished_at

-- replay_rounds 表（回放轮次）
id, run_id, round_idx, status, fail_reason, started_at, finished_at

-- replay_step_logs 表（步骤执行日志）
id, run_id, step_idx, round_idx, action_type, params, status, duration_ms, executed_at, debug_log
```

## 远程控制架构（双通道设计）

### 背景
Sonic Agent 的控制 WebSocket 端点（`/websockets/android/{agentKey}/{udId}/sync`）存在延迟高、协议复杂的问题。为实现低延迟实时控制，项目采用双通道设计。

### 通道 1: Sonic Agent WebSocket（原始设计）
- **路径**: 前端 → sync-api (/ws/sync) → RabbitMQ → Sonic Agent → 设备
- **用途**: 备用通道，兼容 Sonic 生态
- **实现**: 
  - `SyncWsHandler`: 接收前端 ActionMessage
  - `DispatchService`: 通过 RabbitMQ 分发到 Agent
  - `CommandPusher`: 直接推送到 Sonic Agent 控制 WS（未使用）

### 通道 2: ADB 直接控制（主用）
- **路径**: 前端 → sync-api (/ws/sync) → ADB → 设备
- **用途**: 低延迟实时控制，主控-从机同步
- **实现**:
  - `SyncWsHandler`: 接收前端 ActionMessage
  - `DirectDispatchService`: 遍历会话设备，调用 AdbCommandExecutor
  - `AdbCommandExecutor`: 
    - 持久化 ADB shell 进程（每设备一个）
    - sendevent 实时触摸（Type B 多点触控协议）
    - Fallback 到 `input tap/swipe`（权限受限时）
    - 30fps 节流优化

### 触摸事件流程
1. 前端 `useGesture` 捕获鼠标事件 → TOUCH_DOWN/MOVE/UP（归一化坐标 0~1）
2. `useSyncWs` 通过 WebSocket 发送到 `/ws/sync`
3. `SyncWsHandler` 解析 ActionMessage，调用 `DirectDispatchService.dispatch()`
4. `DirectDispatchService` 遍历会话设备（主控 + 从机），调用 `AdbCommandExecutor.execute()`
5. `AdbCommandExecutor`:
   - 坐标转换: 归一化 → 像素（乘以设备分辨率）
   - sendevent 模式: 写入 `/dev/input/eventX`（ABS_MT_SLOT、ABS_MT_TRACKING_ID、ABS_MT_POSITION_X/Y）
   - Fallback 模式: 记录起点/终点，UP 时执行 `input swipe`

### 关键优化
- **持久化 shell 进程**: 避免每次触摸建立 ADB 连接（~50ms 开销）
- **sendevent vs input**: sendevent 延迟 <10ms，input 延迟 ~100ms
- **30fps 节流**: MOVE 事件合并，避免 ADB 拥塞
- **masterOnly/slaveOnly**: OCR 模式仅主机执行，从机通过 REST tap 单独处理

### 相关文件
- `sync-api/src/main/java/com/sync/api/ws/SyncWsHandler.java`
- `sync-api/src/main/java/com/sync/api/service/DirectDispatchService.java`
- `sync-api/src/main/java/com/sync/api/service/AdbCommandExecutor.java`
- `sync-frontend/src/composables/useGesture.ts`
- `sync-frontend/src/composables/useSyncWs.ts`

## 脚本录制与回放架构

### 录制流程
1. ConsoleView 开启录制模式（`recordMode = true`）
2. 用户操作主控设备，`sendAction()` 记录到 `recordedSteps`
3. OCR 模式: TAP_TEXT（文字目标）、TAP_IMAGE（模板截图）
4. 非 OCR 模式: SWIPE、KEY_EVENT、LONG_PRESS、INPUT_EVENT
5. 用户手动添加 WAIT、ASSERT 步骤
6. 保存脚本: POST `/api/replay/scripts` → 创建 ReplayScript + ReplayStep[]

### 回放流程
1. ReplayView 选择脚本和目标设备，设置重复次数（1-100）
2. POST `/api/replay/scripts/{id}/replay` → 返回 runId
3. `ReplayService.replayAsync()` 异步执行:
   - 创建 ReplayRun 记录
   - 循环 repeatCount 轮:
     - 创建 ReplayRound 记录
     - 执行每个步骤:
       - 截图（before）
       - `executeStep()`: 根据类型执行（OCR/模板/ADB）
       - 截图（after）
       - 保存 ReplayStepLog（含 debugLog）
     - 标记 Round 状态（passed/failed）
   - 标记 Run 状态（done/error/stopped）
4. 前端通过 SSE `/api/replay/run/{runId}/stream` 实时接收步骤事件
5. 完成后查看报告: GET `/api/replay/tasks/{runId}/report`

### 步骤执行逻辑
- **TAP_TEXT**: OCR 识别文字 → 点击坐标（3 次重试，间隔 3s）
- **TAP_IMAGE**: SIFT 模板匹配 → 点击坐标（失败则使用 hint 坐标）
- **SWIPE**: `adb shell input swipe x1 y1 x2 y2 duration`
- **KEY_EVENT**: `adb shell input keyevent keyCode`
- **LONG_PRESS**: `adb shell input swipe x y x y duration`
- **INPUT_EVENT**: `adb shell input text "escaped_text"`
- **WAIT**: `Thread.sleep(durationMs)`
- **ASSERT**: OCR 全图扫描 → 检查期望文字是否存在

### 相关文件
- `sync-api/src/main/java/com/sync/api/service/ReplayService.java`
- `sync-api/src/main/java/com/sync/api/service/ReplayStepLogService.java`
- `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`
- `sync-core/src/main/java/com/sync/core/entity/Replay*.java`
- `sync-frontend/src/views/RecordView.vue`
- `sync-frontend/src/views/ReplayView.vue`

## OCR 服务集成

### Python OCR 服务（sync-ocr）
- **框架**: FastAPI + Uvicorn（端口 8000）
- **引擎**: easyocr（中文模型）+ OpenCV SIFT
- **API**:
  - POST `/ocr/click_by_text`: 文字识别 + 点击坐标
  - POST `/ocr/nearest_text`: 最近文字识别
  - POST `/ocr/scan_all`: 全图文字扫描
  - POST `/ocr/find_template`: SIFT 模板匹配

### Java 代理（OcrProxyService）
- **配置**: `ocr.service.url=http://localhost:8000`
- **调用**: RestTemplate POST 请求
- **超时**: 默认 30s（OCR 识别较慢）

### 启动 OCR 服务
```bash
cd ~/sync-platform/sync-ocr
pip install -r requirements.txt  # 首次安装
nohup bash start.sh > /tmp/sync-ocr.log 2>&1 &
```

## 启动命令（详见 DEV.md）

```bash
docker start sync-mysql sync-redis sync-rabbitmq
mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q
nohup mvn -f ~/sync-platform/sync-api/pom.xml spring-boot:run > /tmp/sync-api.log 2>&1 &
cd ~/sonic && nohup java -Dfile.encoding=utf-8 -jar sonic-agent-macosx-arm64.jar > /tmp/sonic-agent.log 2>&1 &
cd ~/sync-platform/sync-frontend && npm run dev > /tmp/sync-frontend.log 2>&1 &
```

完整启动指南：`DEV.md`

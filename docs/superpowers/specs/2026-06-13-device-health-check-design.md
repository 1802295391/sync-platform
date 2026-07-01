# 设备健康检测 设计文档

**日期**：2026-06-13
**目标**：为 sync-platform 增加设备在线状态的"标离线/探活"兜底机制,修复"设备实际掉线但 DB 仍 online"的脏状态问题,并在前端暴露设备健康(状态 + 最后在线时间 + 手动探活)。

## 背景与问题

当前设备上线/离线状态的真实现状(已核对源码):

- `Device.status`(String,`online`/`offline`),有 `updatedAt`,**无 `lastSeen`**。
- 上线路径齐全:
  - `AdbDeviceScanner.scan()`(本地 adb 设备)→ `DeviceService.syncDevice(AGENT_KEY, info)`,硬编码 `status="ONLINE"`,写 Redis `device:status:{udid}` TTL 30s。
  - 远程 agent 经 Netty WS 上报 `deviceDetail` → `syncDevice`。
- 离线路径有缺口:
  - Agent 主动断连(WS `channelInactive`)→ `markAgentDevicesOffline(agentKey)`,**这条链路是好的**。
  - **`AdbDeviceScanner` 只在 `@PostConstruct` 跑一次,之后不再扫**,且扫到空列表时**不会**把原本 online 的设备标 offline。这是"adb 0 台但 DB 仍 online"的根因。
  - Redis 心跳 key 有 30s TTL,但**没有任何东西监听其过期**。
- `DeviceService.listOnlineDevices()`(定时任务 `SchedulerService.fireOne`、会话/测试集选择器都用它)纯读 DB `findByStatus("online")`,无实时校验。
- `GET /api/devices` 只返回 online 设备 → 离线设备根本传不到前端,`DeviceCard` 虽已支持离线灰显/禁选,但收不到离线数据。

**本质**:有"标上线"的路径,缺"标离线/探活"的兜底。

## 设计决策(brainstorm 已确认)

- 探活信号:**两者都做** —— 周期 adb 重扫(管本地设备)+ 心跳超时 reaper(管远程 agent 设备)。
- 频率/阈值:**60s 扫 / 180s 超时**(保守,开销最小)。
- 前端范围:加 `lastSeen` 列 + 自动刷新 + 手动探活按钮。

## 一、探活机制(两个独立的 60s 定时任务)

### A. 周期 adb 重扫 + 对账(管本地设备)

`AdbDeviceScanner`:

- 保留 `@PostConstruct scanOnStartup()` 做启动即扫。
- 新增 `@Scheduled(fixedDelay = 60_000, initialDelay = 60_000)` 周期调用 `scan()`。
- `scan()` 改造:跑完 `adb devices` 收集"当前在线 udid 集合 `present`",逐个 `syncDevice` 标在线,**最后调用 `deviceService.reconcileLocalDevices(AGENT_KEY, present)`** —— 把 `agentId = local-agent-001` 且 status=online 但不在 `present` 的设备标 offline。

> 注:`@PostConstruct` 与 `@Scheduled(initialDelay=60s)` 不冲突 —— 启动扫一次,之后每 60s 扫一次。

### B. 心跳超时 reaper(管远程 agent 设备)

新建 `DeviceHealthMonitor`(sync-api,`@Service`):

- `@Scheduled(fixedDelay = 60_000)` 调用 `deviceService.reapStaleDevices(Duration.ofSeconds(180))`。
- `reapStaleDevices`:把 status=online 且 `lastSeen != null && lastSeen.isBefore(now - threshold)` 的设备标 offline。
- `lastSeen == null`(老数据/从未经新路径上报)→ 视为"未纳入追踪",**跳过**,避免首次启动把所有历史 online 行误杀。
- 覆盖 agent 半开连接(WS 没触发 `channelInactive` 但已不再上报 deviceDetail)的场景。

两个任务把设备置 offline 时,均同步删 Redis `device:status:{udid}` key,与现有 `markAgentDevicesOffline` 行为一致。

## 二、数据模型与后端接口

### schema

`devices` 表加列:

```sql
ALTER TABLE devices ADD COLUMN last_seen DATETIME NULL COMMENT '最后确认在线时间';
```

同步写入 `sync-api/src/main/resources/schema.sql`,并对运行库手动执行(`ddl-auto=validate`,schema.sql 不会自动应用到运行库)。

### Device 实体

`sync-core/.../entity/Device.java` 加字段:

```java
@Column(name = "last_seen")
private LocalDateTime lastSeen;
```

### DeviceService(sync-core)

- `syncDevice()`:在 `if (isOnline)` 分支里追加 `device.setLastSeen(LocalDateTime.now());`。
- 新增 `int reconcileLocalDevices(String agentKey, java.util.Set<String> present)`:
  - 遍历 `deviceRepository.findByAgentId(agentKey)`,对 `status="online"` 且 `!present.contains(udid)` 的设备置 offline(save + 删 Redis key),返回标离线台数。
- 新增 `int reapStaleDevices(java.time.Duration threshold)`:
  - 遍历 `deviceRepository.findByStatus("online")`,对 `lastSeen != null && lastSeen.isBefore(now.minus(threshold))` 的设备置 offline(save + 删 Redis key),返回标离线台数。
- 新增 `List<Device> listAllDevices()` → `deviceRepository.findAll()`(管理视图用)。

### DeviceController(sync-api)

- 新增 `GET /api/devices/all` → `deviceService.listAllDevices()`(含离线 + lastSeen)。
- `GET /api/devices` **保持不变**(只返回 online;测试集/定时/会话选择器继续依赖它)。
- 手动探活复用现有 `POST /api/devices/sync`(现在 `scan()` 带对账,返回 `{synced: count}`)。

## 三、前端

- **types** `Device` 加 `lastSeen: string | null`。
- **api/devices.ts** 加:
  - `fetchAllDevices(): Promise<Device[]>` → `GET /devices/all`。
  - `probeDevices(): Promise<{synced:number}>` → `POST /devices/sync`。
- **useDeviceStore**:`fetchAll()` 改调 `fetchAllDevices()`(离线设备得以显示;`DeviceCard` 已支持灰显/禁选/离线标签,无需改其交互逻辑)。
- **DevicesView.vue**:
  - 工具栏加「立即探活」按钮 → `await probeDevices()` 后 `deviceStore.fetchAll()`,`ElMessage` 提示同步台数。
  - `onMounted` 起 `setInterval(() => deviceStore.fetchAll(), 30_000)`,`onUnmounted` 清除。
- **DeviceCard.vue**:在 `.meta` 下加一行"最后在线:`{相对时间}`",由 `lastSeen` 格式化(刚刚 / x 分钟前 / x 小时前 / —)。

## 测试策略(TDD)

### 后端单测

- `DeviceServiceTest`(sync-core,Mockito):
  - `reconcileLocalDevices`:只把"消失的本地在线设备"标 offline,保留仍在 `present` 的;不动其它 agent 的设备。
  - `reapStaleDevices`:命中 `lastSeen` 超 180s 的;跳过新鲜的;跳过 `lastSeen=null` 的。
  - `syncDevice`:在线分支写 `lastSeen`。
- `AdbDeviceScannerTest`(sync-api,Mockito):`scan()` 完成后以正确的 `present` 集合调用 `deviceService.reconcileLocalDevices`(mock `listAdbDevices` 私有逻辑,或抽出可注入的 adb 列举点)。

### 集成冒烟(重启前先问用户)

1. 启动 sync-api,`GET /api/devices/all` 返回含 lastSeen 的全量列表。
2. 模拟设备消失(拔线 / adb 列表变空)→ ≤60s 后该设备 `status` 转 offline。
3. 前端 `/devices` 页:离线设备灰显、显示"最后在线"、「立即探活」按钮可手动触发同步、列表 30s 自动刷新。

## 约束与非目标

- 不引入新依赖,复用现有 Redis 与 Spring `@Scheduled`。
- `listOnlineDevices` 语义不变 → 定时任务/会话/测试集选择器零影响。
- 不改 agent 协议、不改 Netty WS 断连逻辑(已正确)。
- iOS 不在范围(平台沿用现状)。

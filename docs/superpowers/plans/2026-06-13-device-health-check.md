# 设备健康检测 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 给 sync-platform 增加"标离线/探活"兜底:周期 adb 重扫对账(本地设备)+ 心跳超时 reaper(远程 agent 设备),并在前端暴露设备状态、最后在线时间与手动探活。

**Architecture:** 两个独立的 60s `@Scheduled` 任务。`AdbDeviceScanner` 周期重扫并对账(adb 列表里消失的本地在线设备标 offline);新增 `DeviceHealthMonitor` 周期把 `lastSeen` 超 180s 的 online 设备标 offline。`Device` 加 `lastSeen` 时间戳,在线上报时刷新。前端设备列表改取全量(含离线)、显示最后在线时间、加手动探活按钮 + 30s 自动刷新。

**Tech Stack:** Spring Boot 3.2.5 / Java 17 / Maven 多模块(sync-common→sync-core→sync-gateway→sync-api)/ JUnit5 + Mockito / MySQL(`ddl-auto=validate`)/ Vue3 + Vite + Pinia + Element Plus(TypeScript)。

---

## 关键约定(执行前必读)

- Maven 全路径:`/opt/homebrew/bin/mvn`。所有命令在 `/Users/mt/sync-platform` 下执行。
- **构建坑**:`-pl sync-api -am test -Dtest=X` 会失败(`-am` 把 `-Dtest` 应用到上游模块,匹配不到测试)。正确做法:先 `install` 上游模块(`-DskipTests`),再对目标模块 `test -Dtest=X`(**不带 `-am`**)。
- 运行库:MySQL 在 `127.0.0.1:3307`,库 `sync_platform`,账号 `root` / 密码 `sync123`。本地客户端 `/usr/local/mysql/bin/mysql`,连接需加 `--ssl-mode=DISABLED`。`ddl-auto=validate` → 实体新增列必须先对运行库手动 `ALTER`,否则 sync-api 启动校验失败。
- 本地 adb 设备的 `agentId` 固定为 `local-agent-001`(见 `AdbDeviceScanner.AGENT_KEY`)。
- 设备状态字符串:在线 `"online"`,离线 `"offline"`。
- 前端无单测框架,前端任务用 `npx vue-tsc --noEmit`(类型检查)+ `npm run build` 验证。
- `@EnableScheduling` 已在 `SyncApiApplication` 开启,无需改动。

---

## File Structure

**后端(sync-core)**
- `entity/Device.java` — 加 `lastSeen` 字段。
- `service/DeviceService.java` — `syncDevice` 刷新 `lastSeen`;新增 `reconcileLocalDevices`、`reapStaleDevices`、`listAllDevices`。
- `test/.../service/DeviceServiceTest.java` — 新增 3 组单测。

**后端(sync-api)**
- `service/AdbDeviceScanner.java` — `listAdbDevices` 改包级可见;`scan()` 收集 present 集合并调对账;新增 `@Scheduled` 周期扫。
- `service/DeviceHealthMonitor.java`(新建)— `@Scheduled` reaper,委托 `DeviceService.reapStaleDevices(180s)`。
- `controller/DeviceController.java` — 新增 `GET /api/devices/all`。
- `test/.../service/AdbDeviceScannerTest.java`(新建)。
- `test/.../service/DeviceHealthMonitorTest.java`(新建)。

**后端(资源)**
- `sync-api/src/main/resources/schema.sql` — 追加 `devices.last_seen` 列。

**前端(sync-frontend)**
- `src/types/index.ts` — `Device` 加 `lastSeen`。
- `src/api/devices.ts` — 加 `fetchAllDevices`、`probeDevices`。
- `src/stores/useDeviceStore.ts` — `fetchAll` 改调 `fetchAllDevices`。
- `src/views/DevicesView.vue` — 加「立即探活」按钮 + 30s 自动刷新。
- `src/components/DeviceCard.vue` — 加"最后在线"一行。

---

## Task 1: 数据模型 — Device.lastSeen + schema.sql

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/entity/Device.java:41-42`
- Modify: `sync-api/src/main/resources/schema.sql`(文件末尾追加)

> 运行库 `ALTER` 放在 Task 8(重启前统一执行),本任务只改实体与 schema.sql。单测不启动 Spring,故本任务不受运行库缺列影响。

- [ ] **Step 1: Device 实体加 lastSeen 字段**

在 `Device.java` 的 `updated_at` 字段(第 41-42 行)之后、`@PrePersist` 之前插入:

```java
    @Column(name = "last_seen")
    private LocalDateTime lastSeen;
```

（`Device.java` 第 5 行已 `import java.time.LocalDateTime;`,无需新增 import。）

- [ ] **Step 2: schema.sql 追加列**

在 `sync-api/src/main/resources/schema.sql` 文件**末尾**追加:

```sql

-- 设备健康检测:最后确认在线时间
ALTER TABLE devices
  ADD COLUMN IF NOT EXISTS last_seen DATETIME NULL COMMENT '最后确认在线时间';
```

- [ ] **Step 3: 编译 sync-core 确认实体可编译**

Run: `/opt/homebrew/bin/mvn -pl sync-common install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-core -o compile -q`
Expected: BUILD SUCCESS(无编译错误)。

- [ ] **Step 4: Commit**

```bash
git add sync-core/src/main/java/com/sync/core/entity/Device.java sync-api/src/main/resources/schema.sql
git commit -m "feat(device-health): Device 加 lastSeen 字段 + schema"
```

---

## Task 2: DeviceService — lastSeen 刷新 + reconcile + reap + listAll(TDD)

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/service/DeviceService.java`
- Test: `sync-core/src/test/java/com/sync/core/service/DeviceServiceTest.java`

- [ ] **Step 1: 先写失败测试**

在 `DeviceServiceTest.java` 中:

(1) 文件顶部 import 区(现有 import 之后)追加:

```java
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
```

(2) 在类内(`shouldReturnStreamInfo` 之后)追加一个 helper 和测试方法:

```java
    private Device dev(String udid, String status) {
        Device d = new Device();
        d.setUdid(udid);
        d.setStatus(status);
        d.setAgentId("local-agent-001");
        return d;
    }

    @Test
    void syncDeviceSetsLastSeenWhenOnline() {
        when(deviceRepository.findByUdid("UDID_001")).thenReturn(Optional.empty());
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        deviceService.syncDevice("agent_01", sonicInfo());

        verify(deviceRepository).save(argThat(d -> d.getLastSeen() != null));
    }

    @Test
    void reconcileMarksMissingLocalDevicesOffline() {
        Device a = dev("A", "online");   // 仍在 adb 列表 → 保留
        Device b = dev("B", "online");   // 已从 adb 消失 → 标离线
        Device c = dev("C", "offline");  // 本来就离线 → 不动
        when(deviceRepository.findByAgentId("local-agent-001")).thenReturn(List.of(a, b, c));
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        int offlined = deviceService.reconcileLocalDevices("local-agent-001", Set.of("A"));

        assertEquals(1, offlined);
        assertEquals("offline", b.getStatus());
        assertEquals("online", a.getStatus());
        verify(deviceRepository).save(b);
        verify(deviceRepository, never()).save(a);
        verify(deviceRepository, never()).save(c);
    }

    @Test
    void reapMarksStaleOnlineDevicesOffline() {
        Device fresh = dev("F", "online");
        fresh.setLastSeen(LocalDateTime.now().minusSeconds(30));
        Device stale = dev("S", "online");
        stale.setLastSeen(LocalDateTime.now().minusSeconds(300));
        Device nullSeen = dev("N", "online");   // lastSeen == null → 跳过
        when(deviceRepository.findByStatus("online")).thenReturn(List.of(fresh, stale, nullSeen));
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        int offlined = deviceService.reapStaleDevices(Duration.ofSeconds(180));

        assertEquals(1, offlined);
        assertEquals("offline", stale.getStatus());
        assertEquals("online", fresh.getStatus());
        assertEquals("online", nullSeen.getStatus());
        verify(deviceRepository).save(stale);
        verify(deviceRepository, never()).save(fresh);
        verify(deviceRepository, never()).save(nullSeen);
    }

    @Test
    void listAllDevicesReturnsRepoFindAll() {
        Device a = dev("A", "online");
        Device b = dev("B", "offline");
        when(deviceRepository.findAll()).thenReturn(List.of(a, b));

        assertEquals(2, deviceService.listAllDevices().size());
    }
```

- [ ] **Step 2: 跑测试确认失败**

Run: `/opt/homebrew/bin/mvn -pl sync-common install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-core -o test -Dtest=DeviceServiceTest -q`
Expected: 编译失败 / 测试失败 —— `reconcileLocalDevices`、`reapStaleDevices`、`listAllDevices` 方法不存在,`syncDeviceSetsLastSeenWhenOnline` 因 lastSeen 未设置而失败。

- [ ] **Step 3: 实现 DeviceService 改动**

(1) `DeviceService.java` import 区(第 12 行 `import java.time.Duration;` 之后)追加:

```java
import java.time.LocalDateTime;
import java.util.Set;
```

(2) `syncDevice` 的 `if (isOnline)` 分支(现第 59-62 行)改为在置 online 时刷新 lastSeen:

```java
        if (isOnline) {
            device.setStatus("online");
            device.setLastSeen(LocalDateTime.now());
            redisTemplate.opsForValue().set(DEVICE_STATUS_KEY + udid, agentKey, HEARTBEAT_TTL);
        } else {
            device.setStatus("offline");
            redisTemplate.delete(DEVICE_STATUS_KEY + udid);
        }
```

(3) 在 `markAgentDevicesOffline` 方法(现第 73-80 行)之后追加三个方法:

```java
    /**
     * 本地 adb 重扫对账:把 agentKey 下 status=online 但已不在 present 集合的设备标 offline。
     * @return 标为离线的台数
     */
    @Transactional
    public int reconcileLocalDevices(String agentKey, Set<String> present) {
        List<Device> devices = deviceRepository.findByAgentId(agentKey);
        int offlined = 0;
        for (Device d : devices) {
            if ("online".equals(d.getStatus()) && !present.contains(d.getUdid())) {
                d.setStatus("offline");
                deviceRepository.save(d);
                redisTemplate.delete(DEVICE_STATUS_KEY + d.getUdid());
                offlined++;
            }
        }
        return offlined;
    }

    /**
     * 心跳超时回收:把 status=online 且 lastSeen 早于 (now - threshold) 的设备标 offline。
     * lastSeen 为 null 视为未纳入追踪,跳过。
     * @return 标为离线的台数
     */
    @Transactional
    public int reapStaleDevices(Duration threshold) {
        LocalDateTime cutoff = LocalDateTime.now().minus(threshold);
        List<Device> online = deviceRepository.findByStatus("online");
        int offlined = 0;
        for (Device d : online) {
            if (d.getLastSeen() != null && d.getLastSeen().isBefore(cutoff)) {
                d.setStatus("offline");
                deviceRepository.save(d);
                redisTemplate.delete(DEVICE_STATUS_KEY + d.getUdid());
                offlined++;
            }
        }
        return offlined;
    }

    /** 全量设备(含离线),供设备管理视图使用。 */
    public List<Device> listAllDevices() {
        return deviceRepository.findAll();
    }
```

- [ ] **Step 4: 跑测试确认通过**

Run: `/opt/homebrew/bin/mvn -pl sync-common install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-core -o test -Dtest=DeviceServiceTest -q`
Expected: BUILD SUCCESS,DeviceServiceTest 全部通过(原 3 个 + 新 4 个 = 7 个)。

- [ ] **Step 5: Commit**

```bash
git add sync-core/src/main/java/com/sync/core/service/DeviceService.java sync-core/src/test/java/com/sync/core/service/DeviceServiceTest.java
git commit -m "feat(device-health): DeviceService 刷新 lastSeen + reconcile/reap/listAll(TDD)"
```

---

## Task 3: AdbDeviceScanner — 周期重扫 + 对账(TDD)

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/AdbDeviceScanner.java`
- Test: `sync-api/src/test/java/com/sync/api/service/AdbDeviceScannerTest.java`(新建)

- [ ] **Step 1: 先写失败测试**

新建 `sync-api/src/test/java/com/sync/api/service/AdbDeviceScannerTest.java`:

```java
package com.sync.api.service;

import com.sync.core.service.DeviceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdbDeviceScannerTest {

    @Mock DeviceService deviceService;

    @Test
    void scanReconcilesWithEmptyPresentSetWhenAdbReturnsNothing() {
        AdbDeviceScanner scanner = spy(new AdbDeviceScanner(deviceService));
        doReturn(List.of()).when(scanner).listAdbDevices();

        scanner.scan();

        // adb 无设备时,仍应以空集合对账(把原本 online 的本地设备标离线)
        verify(deviceService).reconcileLocalDevices("local-agent-001", Collections.emptySet());
        verify(deviceService, never()).syncDevice(any(), any());
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-api -o test -Dtest=AdbDeviceScannerTest -q`
Expected: 编译失败 —— `listAdbDevices()` 当前是 `private`(无法 spy)、`reconcileLocalDevices` 调用尚未加入 `scan()`。

- [ ] **Step 3: 实现 AdbDeviceScanner 改动**

(1) `listAdbDevices()` 由 `private` 改为包级可见(便于测试 spy)。把第 68 行:

```java
    private List<String> listAdbDevices() {
```

改为:

```java
    List<String> listAdbDevices() {
```

(2) 替换 `scan()` 方法(现第 47-61 行)为:

```java
    public int scan() {
        List<String> udids = listAdbDevices();
        java.util.Set<String> present = new java.util.HashSet<>(udids);
        int count = 0;
        for (String udid : udids) {
            try {
                AgentMessage.DeviceInfo info = queryDeviceInfo(udid);
                deviceService.syncDevice(AGENT_KEY, info);
                count++;
            } catch (Exception e) {
                log.warn("Failed to sync adb device {}: {}", udid, e.getMessage());
            }
        }
        int offlined = deviceService.reconcileLocalDevices(AGENT_KEY, present);
        log.info("adb scan complete: {}/{} synced, {} offlined", count, udids.size(), offlined);
        return count;
    }
```

(3) 在 `scanOnStartup()`(`@PostConstruct`,现第 35-39 行)之后追加周期扫方法:

```java
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void periodicScan() {
        scan();
    }
```

- [ ] **Step 4: 跑测试确认通过**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-api -o test -Dtest=AdbDeviceScannerTest -q`
Expected: BUILD SUCCESS,AdbDeviceScannerTest 通过。

- [ ] **Step 5: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/service/AdbDeviceScanner.java sync-api/src/test/java/com/sync/api/service/AdbDeviceScannerTest.java
git commit -m "feat(device-health): adb 周期重扫 + present 集合对账(TDD)"
```

---

## Task 4: DeviceHealthMonitor — 心跳超时 reaper(TDD)

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/DeviceHealthMonitor.java`
- Test: `sync-api/src/test/java/com/sync/api/service/DeviceHealthMonitorTest.java`(新建)

- [ ] **Step 1: 先写失败测试**

新建 `sync-api/src/test/java/com/sync/api/service/DeviceHealthMonitorTest.java`:

```java
package com.sync.api.service;

import com.sync.core.service.DeviceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DeviceHealthMonitorTest {

    @Mock DeviceService deviceService;
    @InjectMocks DeviceHealthMonitor monitor;

    @Test
    void reapDelegatesWith180sThreshold() {
        monitor.reapStaleDevices();
        verify(deviceService).reapStaleDevices(Duration.ofSeconds(180));
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-api -o test -Dtest=DeviceHealthMonitorTest -q`
Expected: 编译失败 —— `DeviceHealthMonitor` 类不存在。

- [ ] **Step 3: 实现 DeviceHealthMonitor**

新建 `sync-api/src/main/java/com/sync/api/service/DeviceHealthMonitor.java`:

```java
package com.sync.api.service;

import com.sync.core.service.DeviceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 心跳超时回收:周期把长时间未上报(lastSeen 超阈值)的 online 设备标为 offline,
 * 覆盖 agent 半开连接(WS 未触发 channelInactive 但已停止上报)的场景。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceHealthMonitor {

    static final Duration STALE_THRESHOLD = Duration.ofSeconds(180);

    private final DeviceService deviceService;

    @Scheduled(fixedDelay = 60_000)
    public void reapStaleDevices() {
        int offlined = deviceService.reapStaleDevices(STALE_THRESHOLD);
        if (offlined > 0) {
            log.info("device health reaper: {} stale device(s) marked offline", offlined);
        }
    }
}
```

- [ ] **Step 4: 跑测试确认通过**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-api -o test -Dtest=DeviceHealthMonitorTest -q`
Expected: BUILD SUCCESS,DeviceHealthMonitorTest 通过。

- [ ] **Step 5: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/service/DeviceHealthMonitor.java sync-api/src/test/java/com/sync/api/service/DeviceHealthMonitorTest.java
git commit -m "feat(device-health): DeviceHealthMonitor 心跳超时 reaper(TDD)"
```

---

## Task 5: DeviceController — GET /api/devices/all

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/DeviceController.java:34-37`

> 该接口无单测(其它 GET 接口同样无 controller 单测,遵循现有约定);正确性在 Task 8 冒烟验证。

- [ ] **Step 1: 加全量列表接口**

在 `DeviceController.java` 的 `listOnline()` 方法(第 34-37 行)之后插入:

```java

    @GetMapping("/all")
    public List<Device> listAll() {
        return deviceService.listAllDevices();
    }
```

- [ ] **Step 2: 编译确认**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-api -o compile -q`
Expected: BUILD SUCCESS。

- [ ] **Step 3: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/controller/DeviceController.java
git commit -m "feat(device-health): GET /api/devices/all 返回全量设备"
```

---

## Task 6: 前端类型 + API 封装

**Files:**
- Modify: `sync-frontend/src/types/index.ts:1-11`
- Modify: `sync-frontend/src/api/devices.ts:4-5`

- [ ] **Step 1: Device 类型加 lastSeen**

`sync-frontend/src/types/index.ts` 的 `Device` 接口(第 1-11 行),在 `status` 字段后追加一行:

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
  lastSeen: string | null
}
```

- [ ] **Step 2: api/devices.ts 加两个函数**

在 `sync-frontend/src/api/devices.ts` 的 `fetchDevices`(第 4-5 行)之后插入:

```typescript
export const fetchAllDevices = (): Promise<Device[]> =>
  http.get<Device[]>('/devices/all').then(r => r.data)

export const probeDevices = (): Promise<{ synced: number }> =>
  http.post<{ synced: number }>('/devices/sync').then(r => r.data)
```

- [ ] **Step 3: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit`
Expected: EXIT 0(无类型错误)。

- [ ] **Step 4: Commit**

```bash
git add sync-frontend/src/types/index.ts sync-frontend/src/api/devices.ts
git commit -m "feat(device-health): 前端 Device.lastSeen 类型 + fetchAll/probe API"
```

---

## Task 7: 前端 — store 切全量 + DevicesView 探活/自动刷新 + DeviceCard 最后在线

**Files:**
- Modify: `sync-frontend/src/stores/useDeviceStore.ts:3` 与 `:15`
- Modify: `sync-frontend/src/views/DevicesView.vue`
- Modify: `sync-frontend/src/components/DeviceCard.vue`

- [ ] **Step 1: useDeviceStore 改取全量设备**

`sync-frontend/src/stores/useDeviceStore.ts`:

(1) 第 3 行 import 改为:

```typescript
import { fetchAllDevices } from '../api/devices'
```

(2) 第 15 行 `devices.value = await fetchDevices()` 改为:

```typescript
      devices.value = await fetchAllDevices()
```

- [ ] **Step 2: DevicesView 加「立即探活」按钮 + 30s 自动刷新**

把 `sync-frontend/src/views/DevicesView.vue` 整文件替换为:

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
        在线: <strong>{{ onlineCount }}</strong> / {{ deviceStore.devices.length }} 台
      </span>
      <el-button :loading="probing" @click="onProbe">立即探活</el-button>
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
import { ref, computed, onMounted, onUnmounted, reactive } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useDeviceStore } from '../stores/useDeviceStore'
import { probeDevices } from '../api/devices'
import DeviceCard from '../components/DeviceCard.vue'

const router = useRouter()
const deviceStore = useDeviceStore()
const search = ref('')
const probing = ref(false)
const selectedMap = reactive<Record<number, boolean>>({})

let timer: ReturnType<typeof setInterval> | undefined

onMounted(() => {
  deviceStore.fetchAll()
  timer = setInterval(() => deviceStore.fetchAll(), 30_000)
})
onUnmounted(() => {
  if (timer) clearInterval(timer)
})

const filteredDevices = computed(() =>
  deviceStore.devices.filter(d =>
    !search.value ||
    d.brand.toLowerCase().includes(search.value.toLowerCase()) ||
    d.model.toLowerCase().includes(search.value.toLowerCase())
  )
)

const onlineCount = computed(() => deviceStore.devices.filter(d => d.status === 'online').length)
const selectedIds = computed(() => Object.keys(selectedMap).filter(id => selectedMap[Number(id)]).map(Number))

async function onProbe() {
  probing.value = true
  try {
    const { synced } = await probeDevices()
    await deviceStore.fetchAll()
    ElMessage.success(`探活完成,在线 ${synced} 台`)
  } catch {
    ElMessage.error('探活失败')
  } finally {
    probing.value = false
  }
}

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

- [ ] **Step 3: DeviceCard 加"最后在线"一行**

把 `sync-frontend/src/components/DeviceCard.vue` 整文件替换为:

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
    <div class="last-seen">最后在线:{{ lastSeenLabel }}</div>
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
        @click.stop="router.push(`/devices/${device.id}/stream`)"
      >预览</el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import type { Device } from '../types'

const router = useRouter()
const props = withDefaults(defineProps<{ device: Device; modelValue?: boolean }>(), { modelValue: false })
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()

const lastSeenLabel = computed(() => {
  const ts = props.device.lastSeen
  if (!ts) return '—'
  const diffMs = Date.now() - new Date(ts).getTime()
  if (diffMs < 0) return '刚刚'
  const min = Math.floor(diffMs / 60000)
  if (min < 1) return '刚刚'
  if (min < 60) return `${min} 分钟前`
  const hr = Math.floor(min / 60)
  if (hr < 24) return `${hr} 小时前`
  return `${Math.floor(hr / 24)} 天前`
})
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
.last-seen { font-size: 11px; color: #64748b; margin-top: 2px; }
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

- [ ] **Step 4: 类型检查 + 构建**

Run: `cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit && npm run build`
Expected: 两步均 EXIT 0(仅可能有既有的 chunk-size 警告,无报错)。

- [ ] **Step 5: Commit**

```bash
git add sync-frontend/src/stores/useDeviceStore.ts sync-frontend/src/views/DevicesView.vue sync-frontend/src/components/DeviceCard.vue
git commit -m "feat(device-health): 设备列表全量展示 + 立即探活 + 自动刷新 + 最后在线"
```

---

## Task 8: 集成验证 + 运行库迁移 + 冒烟(重启前先问用户)

**Files:** 无代码改动,仅迁移 + 重启 + 验证。

- [ ] **Step 1: 后端全测回归**

Run: `/opt/homebrew/bin/mvn -pl sync-common,sync-gateway,sync-core install -DskipTests -q && /opt/homebrew/bin/mvn -pl sync-api -o test -q`
Expected: BUILD SUCCESS,全部测试通过(含本次新增 DeviceServiceTest/AdbDeviceScannerTest/DeviceHealthMonitorTest)。

- [ ] **Step 2: 对运行库执行迁移**

Run:

```bash
/usr/local/mysql/bin/mysql -h127.0.0.1 -P3307 -uroot -psync123 --ssl-mode=DISABLED sync_platform <<'SQL'
ALTER TABLE devices ADD COLUMN last_seen DATETIME NULL COMMENT '最后确认在线时间';
SQL
```

验证列已存在:

```bash
/usr/local/mysql/bin/mysql -h127.0.0.1 -P3307 -uroot -psync123 --ssl-mode=DISABLED sync_platform -e "SHOW COLUMNS FROM devices LIKE 'last_seen';"
```

Expected: 输出含 `last_seen` 行。

- [ ] **Step 3: 重启 sync-api(先征得用户同意)**

> **重启前必须先问用户**(执行环境里有正在运行的 sync-api)。征得同意后:

```bash
# 停旧进程(找到占用 8080 的 java 进程 PID 后 kill)
lsof -nP -iTCP:8080 -sTCP:LISTEN
# kill <PID>;确认端口释放后启动新构建:
cd /Users/mt/sync-platform && nohup /opt/homebrew/bin/mvn -pl sync-api spring-boot:run > /tmp/sync-api.log 2>&1 &
```

等待日志出现 `Started SyncApiApplication`(无 `SchemaManagementException`)。

- [ ] **Step 4: 后端接口冒烟**

```bash
# 全量列表(含 lastSeen 字段)
curl -s http://localhost:8080/api/devices/all | head -c 600; echo
# 只在线
curl -s http://localhost:8080/api/devices | head -c 600; echo
# 手动探活
curl -s -X POST http://localhost:8080/api/devices/sync; echo
```

Expected:
- `/api/devices/all` 每个设备对象含 `lastSeen` 字段(在线设备非 null)。
- `/api/devices` 仍只返回 `status=online` 的设备。
- `/api/devices/sync` 返回 `{"synced":N}`。
- 观察日志:无 adb 设备时出现 `adb scan complete: 0/0 synced, K offlined`(K 为被对账标离线的本地在线设备数);约 60s 后 reaper 日志(若有超时设备)。

- [ ] **Step 5: 前端冒烟**

确保前端 dev server 运行(`cd sync-frontend && npm run dev`,注意是 **https**),用浏览器打开 `https://localhost:5173/devices`,确认:
- 列表显示全部设备(含离线,离线卡片灰显 + "离线" 标签)。
- 每张卡片显示"最后在线:…"。
- 点「立即探活」→ 触发同步、列表刷新、弹出"探活完成"提示。
- 顶部计数显示"在线 X / 总 Y 台"。

- [ ] **Step 6: 完成开发分支收尾**

Announce: "I'm using the finishing-a-development-branch skill to complete this work."
**REQUIRED SUB-SKILL:** 使用 superpowers:finishing-a-development-branch,核对测试、向用户呈现合并/PR/清理选项并执行所选项。

---

## 自查记录(规划者已核对)

- **Spec 覆盖**:探活机制 A(Task 3)、B(Task 4)、lastSeen 模型(Task 1/2)、接口(Task 5)、前端三项(Task 6/7)、测试与冒烟(Task 2/3/4/8)均有对应任务,无遗漏。
- **占位符**:无 TBD/TODO,每个改动步骤均含完整代码。
- **类型一致**:`reconcileLocalDevices(String, Set<String>)`、`reapStaleDevices(Duration)`、`listAllDevices()`、`fetchAllDevices()`、`probeDevices()`、`Device.lastSeen` 在定义处与调用处签名/字段名一致;`AGENT_KEY="local-agent-001"` 与测试断言一致;状态串统一 `"online"/"offline"`;阈值 `Duration.ofSeconds(180)` 在 `DeviceHealthMonitor` 与其测试一致。

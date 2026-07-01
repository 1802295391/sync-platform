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
        <el-switch
          v-model="ocrMode"
          active-text="OCR"
          inactive-text=""
          style="margin-left: 12px"
        />
        <el-tag v-if="ocrMode" type="warning" size="small">OCR 模式</el-tag>
        <el-switch
          v-model="recordMode"
          active-text="录制"
          inactive-text=""
          style="margin-left: 12px"
          @change="onRecordModeChange"
        />
        <el-tag v-if="recordMode" type="danger" size="small">
          录制中 ({{ recordedSteps.length }} 步)
        </el-tag>
        <template v-if="recordMode && recordedSteps.length > 0">
          <el-input
            v-model="saveScriptName"
            placeholder="脚本名称"
            style="width: 160px; margin-left: 4px"
            size="small"
          />
          <el-button
            type="primary"
            size="small"
            :loading="savingScript"
            @click="handleSaveScript"
          >
            保存脚本
          </el-button>
        </template>
        <el-button type="danger" size="small" style="margin-left:auto" @click="handleCloseSession">
          关闭会话
        </el-button>
      </div>

      <!-- 主体：左侧主控 + 右侧从机 -->
      <div class="main-area">
        <div class="master-panel">
          <MasterScreen
            ref="masterScreenRef"
            v-if="masterUdid"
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
import { nearestText, ocrClick, scanAll } from '../api/ocr'
import { getScreenshot, tapDevice } from '../api/devices'
import { createScript } from '../api/replay'
import { ElMessage } from 'element-plus'
import type { OcrItem, RecordedStep, CreateScriptRequest } from '../types'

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
const ocrMode = ref(false)
let ocrHintX = 0
let ocrHintY = 0
let touchDownTs = 0  // for swipe duration calculation
// 主机截图：TOUCH_DOWN 时提前开始（与用户按下时间重叠，减少等待）
// @ts-expect-error used in template ref
const masterScreenRef = ref<{ captureFrame: () => string | null } | null>(null)
let masterScreenshotPromise: Promise<string> | null = null
// 主机 B 缓存：tap 后异步 scan_all，同页面重复点击直接查缓存
const masterOcrCache = ref<{ ts: number; items: OcrItem[] } | null>(null)
const MASTER_CACHE_TTL = 3000  // 3s（主机每 tap 可能换页）
const _MAX_HINT_DIST = 0.12    // 与 Python _MAX_HINT_DIST 保持一致
// 层级一：TOUCH_DOWN 时并行预取从机截图（与主机OCR重叠执行）
let slaveScreenshotPromises = new Map<string, Promise<string>>()
// 层级二：tap 完成后后台扫描从机全图，缓存所有文字坐标供下次tap直接查询
interface OcrScanCache { ts: number; items: OcrItem[] }
const slaveOcrCache = new Map<string, OcrScanCache>()
const SLAVE_CACHE_TTL = 5000  // 缓存有效期 5s（超时重新扫描）
// ── 缓存刷新防抖：仅在用户停止交互 2s 后触发，防止与下一次tap的OCR抢资源
let cacheRefreshTimer: ReturnType<typeof setTimeout> | null = null
let lastInteractionTime = 0
const CACHE_REFRESH_IDLE_MS = 2000
// ── Record mode ─────────────────────────────────────────────────────────────
const recordMode     = ref(false)
const recordedSteps  = ref<RecordedStep[]>([])
const saveScriptName = ref('')
const savingScript   = ref(false)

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
  if (ocrMode.value) {
    // KEY_EVENT and INPUT_EVENT always broadcast to all devices (toolbar buttons, text input)
    if (partial.type === 'KEY_EVENT' || partial.type === 'INPUT_EVENT') {
      send({ ...partial, sessionId, ts: Date.now() })
      return
    }

    if (partial.type === 'TOUCH_DOWN') {
      touchDownTs = Date.now()
      ocrHintX = partial.x
      ocrHintY = partial.y
      lastInteractionTime = Date.now()
      // 取消进行中的后台缓存刷新，避免 scan_all 与当前 tap 的 OCR 争抢资源
      if (cacheRefreshTimer) { clearTimeout(cacheRefreshTimer); cacheRefreshTimer = null }
      // 提前开始截图（与用户按住时间重叠，TOUCH_UP 时 await 通常已完成）
      masterScreenshotPromise = getScreenshot(masterUdid.value)
      // 层级一：同时预取从机截图，与主机OCR重叠执行
      slaveScreenshotPromises = new Map(
        slaveUdids.value.map(udid => [udid, getScreenshot(udid)])
      )
    }
    send({ ...partial, sessionId, ts: Date.now(), masterOnly: true })
    if (partial.type === 'TOUCH_UP') {
      const capturedPromise = masterScreenshotPromise
      masterScreenshotPromise = null
      const capturedSlavePromises = slaveScreenshotPromises
      slaveScreenshotPromises = new Map()
      // Detect swipe: displacement from TOUCH_DOWN to TOUCH_UP > 0.05 (normalized)
      const dist = Math.hypot(partial.x - ocrHintX, partial.y - ocrHintY)
      if (dist > 0.05) {
        const duration = Math.max(50, Date.now() - touchDownTs)
        send({
          type: 'SWIPE',
          sessionId,
          ts: Date.now(),
          x: ocrHintX,
          y: ocrHintY,
          x2: partial.x,
          y2: partial.y,
          duration,
          slaveOnly: true,
        })
        // 滑动后页面内容位移，立即作废旧缓存，避免下次 tap 命中错误坐标
        masterOcrCache.value = null
        if (recordMode.value) {
          recordedSteps.value.push({
            type: 'SWIPE',
            hintX: ocrHintX,
            hintY: ocrHintY,
            x2:   partial.x,
            y2:   partial.y,
            durationMs: duration,
          })
          console.log(`[Record] SWIPE steps=${recordedSteps.value.length}`)
        }
        console.log(`[OCR] 滑动同步到从机 dist=${dist.toFixed(3)} dur=${duration}ms`)
        scheduleCacheRefresh()
      } else {
        handleOcrTap(ocrHintX, ocrHintY, capturedPromise, capturedSlavePromises)
      }
    }
  } else {
    send({ ...partial, sessionId, ts: Date.now() })
  }
}

async function handleOcrTap(
  hintX: number,
  hintY: number,
  masterPromise: Promise<string> | null,
  slavePreviews: Map<string, Promise<string>>,
) {
  if (!masterUdid.value) return
  const t0 = Date.now()
  try {
    // 主机识别：层级 B（缓存）→ 层级 A（canvas 帧 + OCR API）
    let detected: Awaited<ReturnType<typeof nearestText>>

    const mc = masterOcrCache.value
    if (mc && Date.now() - mc.ts < MASTER_CACHE_TTL) {
      let bestItem: OcrItem | null = null
      let bestDist = Infinity
      for (const item of mc.items) {
        const d = Math.hypot(item.x - hintX, item.y - hintY)
        if (d < bestDist) { bestDist = d; bestItem = item }
      }
      if (bestItem && bestDist < _MAX_HINT_DIST) {
        detected = { found: true, text: bestItem.text, x: bestItem.x, y: bestItem.y }
        console.log(`[OCR] 主机缓存命中 '${bestItem.text}' dist=${bestDist.toFixed(3)} (${Date.now() - t0}ms)`)
      } else {
        detected = { found: false, text: '', x: 0, y: 0 }
        console.warn(`[OCR] 主机缓存无近邻文字，坐标 fallback (${Date.now() - t0}ms)`)
      }
    } else {
      // 层级 A：screencap（TOUCH_DOWN 已提前开始，await 通常已完成）
      const tScreenshot = Date.now()
      const img = await (masterPromise ?? getScreenshot(masterUdid.value))
      const tGotImg = Date.now()
      detected = await nearestText(img, hintX, hintY)
      const tOcr = Date.now()
      if (detected.found) {
        console.log(`[OCR] 识别到文字='${detected.text}' (${Date.now() - t0}ms) [截图=${tGotImg - tScreenshot}ms OCR=${tOcr - tGotImg}ms]`)
      } else {
        console.warn(`[OCR] 主机未识别到文字，坐标 fallback (${Date.now() - t0}ms)`)
      }
    }

    if (!detected.found) {
      // 主机点击处无可识别文字（图标、"<"、箭头等），降级为坐标 tap
      await Promise.allSettled(
        slaveUdids.value.map(slaveUdid =>
          tapDevice(slaveUdid, hintX, hintY).catch(e =>
            console.error(`[OCR] fallback tap ${slaveUdid}`, e)
          )
        )
      )
      console.log(`[OCR] 端到端(坐标 fallback) ${Date.now() - t0}ms`)
      scheduleCacheRefresh()
      return
    }

    // Record TAP_TEXT step if in record mode
    if (recordMode.value && detected.found) {
      recordedSteps.value.push({
        type: 'TAP_TEXT',
        textTarget: detected.text,
        hintX,
        hintY,
      })
      console.log(`[Record] TAP_TEXT '${detected.text}' steps=${recordedSteps.value.length}`)
    }

    // 3. 对每台从机并行处理
    await Promise.allSettled(
      slaveUdids.value.map(async (slaveUdid) => {
        try {
          // 层级二：缓存命中 → 用主机 detected 坐标选最近匹配
          // 但如果缓存坐标与主机 detected 偏差过大（>0.08），说明布局差异大，降级走精确 OCR
          const cache = slaveOcrCache.get(slaveUdid)
          if (cache && (Date.now() - cache.ts < SLAVE_CACHE_TTL)) {
            const normalize = (s: string) => s.replace(/\s+/g, '').toLowerCase()
            const matches = cache.items.filter(i => normalize(i.text) === normalize(detected.text))
            if (matches.length > 0) {
              let best: OcrItem
              if (matches.length === 1) {
                best = matches[0]
              } else {
                best = matches.reduce((a, b) =>
                  Math.hypot(a.x - detected.x, a.y - detected.y) < Math.hypot(b.x - detected.x, b.y - detected.y) ? a : b
                )
              }
              // 偏差检查：缓存坐标 vs 主机 detected 坐标，超过阈值则不信任缓存
              const cacheDist = Math.hypot(best.x - detected.x, best.y - detected.y)
              if (cacheDist < 0.08) {
                console.log(`[OCR] 从机 ${slaveUdid} 缓存命中 x=${best.x.toFixed(3)} y=${best.y.toFixed(3)} dist=${cacheDist.toFixed(3)} (${Date.now() - t0}ms)`)
                await tapDevice(slaveUdid, best.x, best.y)
                return
              }
              // 偏差过大，降级走精确 OCR
              console.log(`[OCR] 从机 ${slaveUdid} 缓存偏差过大 dist=${cacheDist.toFixed(3)}，降级 OCR`)
              // 继续走下面的 ocrClick 路径
            } else {
              // 缓存中无此文字，也降级走坐标 fallback
              console.warn(`[OCR] 从机 ${slaveUdid} 缓存无'${detected.text}'，坐标 fallback`)
              await tapDevice(slaveUdid, hintX, hintY)
              return
            }
          }

          // 层级一：使用 TOUCH_DOWN 时预取的截图 → OCR
          const tSlaveScreenshot = Date.now()
          const slaveImg = await (slavePreviews.get(slaveUdid) ?? getScreenshot(slaveUdid))
          const tGotSlaveImg = Date.now()
          const result = await ocrClick(slaveImg, detected.text, hintX, hintY)
          const tSlaveOcr = Date.now()
          const tx = result.found ? result.x : hintX
          const ty = result.found ? result.y : hintY
          if (!result.found) {
            console.warn(`[OCR] 从机 ${slaveUdid} 未找到'${detected.text}'，坐标 fallback`)
          } else {
            console.log(`[OCR] 从机 ${slaveUdid} OCR x=${tx.toFixed(3)} y=${ty.toFixed(3)} (${Date.now() - t0}ms) [截图=${tGotSlaveImg - tSlaveScreenshot}ms OCR=${tSlaveOcr - tGotSlaveImg}ms]`)
          }
          await tapDevice(slaveUdid, tx, ty)
          const tTapDone = Date.now()
          if (result.found) {
            console.log(`[OCR] 从机 ${slaveUdid} tap完成=${tTapDone - tSlaveOcr}ms`)
          }
        } catch (e) {
          console.error(`[OCR] 从机 ${slaveUdid} 处理失败`, e)
        }
      })
    )
    console.log(`[OCR] 端到端 ${Date.now() - t0}ms，${slaveUdids.value.length} 台从机`)
  } catch (e) {
    console.error('[OCR] handleOcrTap 失败', e)
  }
  // tap 完成后，等用户停止交互一段时间再后台刷新缓存
  scheduleCacheRefresh()
}

// 空闲刷新调度：仅在用户停止交互 CACHE_REFRESH_IDLE_MS 后触发
// 避免 scan_all 与下一次 tap 的 OCR 争抢同一个 PaddleOCR 实例
function scheduleCacheRefresh() {
  if (cacheRefreshTimer) clearTimeout(cacheRefreshTimer)
  cacheRefreshTimer = setTimeout(() => {
    const idle = Date.now() - lastInteractionTime
    if (idle < CACHE_REFRESH_IDLE_MS) {
      // 期间又有交互了，重新调度
      scheduleCacheRefresh()
      return
    }
    refreshMasterOcrCache()
    refreshSlaveOcrCache()
  }, CACHE_REFRESH_IDLE_MS)
}

// 后台 screencap + scan_all，缓存供下次 tap 直接查询（主机 B 缓存预热）
function refreshMasterOcrCache() {
  ;(async () => {
    try {
      const img = await getScreenshot(masterUdid.value)
      const scan = await scanAll(img)
      masterOcrCache.value = { ts: Date.now(), items: scan.items }
      console.log(`[OCR] 主机缓存刷新 ${scan.items.length} 条`)
    } catch (e) {
      console.warn('[OCR] 主机缓存刷新失败', e)
    }
  })()
}

// 后台扫描所有从机的全图文字，缓存供下次 tap 直接查询（层级二预热）
function refreshSlaveOcrCache() {
  for (const slaveUdid of slaveUdids.value) {
    ;(async () => {
      try {
        const img = await getScreenshot(slaveUdid)
        const scan = await scanAll(img)
        slaveOcrCache.set(slaveUdid, { ts: Date.now(), items: scan.items })
        console.log(`[OCR] 从机 ${slaveUdid} 缓存刷新 ${scan.items.length} 条`)
      } catch (e) {
        console.warn(`[OCR] 从机 ${slaveUdid} 缓存刷新失败`, e)
      }
    })()
  }
}

function onRecordModeChange(val: boolean) {
  if (!val) {
    recordedSteps.value = []
    saveScriptName.value = ''
  }
}

async function handleSaveScript() {
  if (!saveScriptName.value.trim()) {
    ElMessage.warning('请输入脚本名称')
    return
  }
  savingScript.value = true
  try {
    const req: CreateScriptRequest = {
      name:       saveScriptName.value.trim(),
      deviceUdid: masterUdid.value,
      steps:      recordedSteps.value,
    }
    await createScript(req)
    ElMessage.success(`脚本"${req.name}"已保存，共 ${req.steps.length} 步`)
    recordedSteps.value = []
    saveScriptName.value = ''
    recordMode.value = false
  } catch (e) {
    ElMessage.error('保存失败')
    console.error('[Record] save failed', e)
  } finally {
    savingScript.value = false
  }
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
  if (cacheRefreshTimer) { clearTimeout(cacheRefreshTimer); cacheRefreshTimer = null }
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

<template>
  <div class="record-view">
    <!-- ── Left: Stream Panel ─────────────────────────────────────── -->
    <div class="stream-panel">
      <div class="device-select-bar">
        <el-select v-model="selectedUdid" placeholder="选择设备" style="flex: 1">
          <el-option
            v-for="d in onlineDevices"
            :key="d.udid"
            :label="`${d.brand} ${d.model} (${d.udid.slice(-8)})`"
            :value="d.udid"
          />
        </el-select>
        <el-tag v-if="selectedDevice" type="info" size="small">
          {{ selectedDevice.resolutionW }}×{{ selectedDevice.resolutionH }}
        </el-tag>
      </div>

      <div class="canvas-area">
        <MasterScreen
          v-if="selectedUdid"
          :key="selectedUdid"
          :udid="selectedUdid"
          :device="selectedDevice"
          :scrcpy-config="scrcpyConfig"
          ref="masterScreenRef"
          @gesture="handleGesture"
        />
        <el-empty v-else description="请选择设备" style="margin-top: 80px" />
      </div>

      <div v-if="selectedUdid" class="hotkey-bar">
        <span v-if="currentFps > 0" class="fps-display">{{ currentFps }} fps</span>
        <el-button
          v-for="k in HOTKEYS"
          :key="k.code"
          size="small"
          @click="handleKeyEvent(k.code, k.label)"
        >{{ k.label }}</el-button>
      </div>
    </div>

    <!-- ── Right: Tabs Panel ──────────────────────────────────────── -->
    <div class="control-panel">
      <el-tabs v-model="activeTab" class="control-tabs">

        <!-- Tab 1: 录制 & 回放 -->
        <el-tab-pane label="录制 & 回放" name="control">

          <!-- Recording section -->
          <div class="section">
            <div class="section-header">
              <span class="section-title">录制</span>
              <el-switch
                v-model="recordMode"
                active-text="录制中"
                inactive-text="停止"
                @change="onRecordModeChange"
              />
            </div>

            <div class="steps-list">
              <div v-if="recordedSteps.length === 0" class="empty-hint">
                在左侧设备画面操作，步骤将显示在这里
              </div>
              <div
                v-for="(step, i) in recordedSteps"
                :key="i"
                class="step-item"
                :class="{ 'step-identifying': step._identifying }"
              >
                <el-tag
                  size="small"
                  :type="step.type === 'TAP_TEXT' ? 'primary'
                       : step.type === 'SWIPE'    ? 'warning'
                       : step.type === 'WAIT'     ? 'success'
                       : step.type === 'ASSERT'   ? 'danger' : 'info'"
                  style="min-width: 28px; text-align: center"
                >{{ i + 1 }}</el-tag>

                <template v-if="step.type === 'ASSERT'">
                  <el-tag
                    v-for="(txt, ti) in step.assertTexts"
                    :key="ti"
                    size="small"
                    type="success"
                    closable
                    @close="removeAssertText(i, ti)"
                    style="margin-right: 4px"
                  >{{ txt }}</el-tag>
                </template>
                <template v-else>
                  <span class="step-desc">{{ describeStep(step) }}</span>
                  <span v-if="step._identifying" class="step-ocr-hint">识别中…</span>
                  <el-tooltip
                    v-else-if="step.type === 'TAP_TEXT'"
                    content="改为坐标点击"
                    placement="top"
                  >
                    <button class="step-toggle-btn" @click="toggleStepType(i)">坐标</button>
                  </el-tooltip>
                  <el-tooltip
                    v-else-if="step.type === 'SWIPE' && step.x2 === step.hintX && step.y2 === step.hintY"
                    content="改为文字识别点击"
                    placement="top"
                  >
                    <button class="step-toggle-btn" @click="toggleStepType(i)">OCR</button>
                  </el-tooltip>
                </template>
              </div>
            </div>

            <div class="input-bar">
              <el-input
                v-model="textToSend"
                placeholder="输入文本（仅英文/数字/符号）"
                size="small"
                style="flex: 1"
                @keyup.enter="handleSendText"
              />
              <el-button
                type="primary" size="small"
                :disabled="!textToSend || !selectedUdid"
                @click="handleSendText"
              >发送</el-button>
            </div>

            <div v-if="recordedSteps.length > 0" class="save-bar">
              <el-button
                size="small"
                :loading="generatingAssertions"
                :disabled="generatingAssertions"
                @click="openAssertionDialog"
              >生成断言</el-button>
              <el-input
                v-model="saveScriptName"
                placeholder="脚本名称"
                size="small"
                style="flex: 1"
              />
              <el-button
                type="primary" size="small"
                :loading="savingScript"
                :disabled="!saveScriptName || !selectedUdid"
                @click="handleSave"
              >保存</el-button>
              <el-button size="small" @click="clearSteps">清空</el-button>
            </div>
          </div>

          <el-divider style="margin: 12px 0" />

          <!-- Replay config section -->
          <div class="section">
            <div class="section-header">
              <span class="section-title">回放</span>
              <el-button size="small" @click="loadScripts" :loading="loadingScripts">刷新</el-button>
            </div>

            <el-select v-model="replayScriptId" placeholder="选择脚本"
                       style="width: 100%; margin-bottom: 8px">
              <el-option
                v-for="s in scripts" :key="s.id"
                :label="`${s.name} (${s.deviceUdid.slice(-8)})`"
                :value="s.id"
              />
            </el-select>

            <el-select v-model="replayTargetUdid" placeholder="目标设备"
                       style="width: 100%; margin-bottom: 8px">
              <el-option
                v-for="d in onlineDevices" :key="d.udid"
                :label="`${d.brand} ${d.model}`"
                :value="d.udid"
              />
            </el-select>

            <el-button
              type="primary"
              :disabled="!replayScriptId || !replayTargetUdid || replayRunning"
              :loading="replayRunning"
              style="width: 100%"
              @click="handleReplay"
            >开始回放</el-button>
          </div>
        </el-tab-pane>

        <!-- Tab 2: 步骤日志 -->
        <el-tab-pane name="log" class="log-tab-pane">
          <template #label>
            <span>步骤日志</span>
            <el-badge
              v-if="replayRunning"
              is-dot
              style="margin-left: 4px; vertical-align: middle"
            />
          </template>

          <div class="log-section">
            <div class="section-header">
              <span class="section-title">步骤日志</span>
              <span v-if="replayTotalSteps > 0" class="log-progress-text">
                {{ Math.min(replayCompletedSteps, replayTotalSteps) }} / {{ replayTotalSteps }}
                ({{ progressPct }}%)
              </span>
              <el-button
                v-if="stepLogs.length > 0"
                size="small" text
                @click="stepLogs = []"
              >清空</el-button>
            </div>

            <div v-if="stepLogs.length === 0" class="empty-hint">
              回放或录制操作后，实时步骤日志将显示在这里
            </div>

            <div class="timeline" ref="timelineRef">
              <div
                v-for="(entry, i) in stepLogs"
                :key="i"
                class="timeline-entry"
              >
                <div class="timeline-left">
                  <div class="timeline-dot" :class="entry.status === 'error' ? 'error'
                                                    : entry.source === 'record' ? 'record' : 'ok'" />
                  <div v-if="i < stepLogs.length - 1" class="timeline-line" />
                </div>

                <div class="timeline-card">
                  <div class="timeline-card-header">
                    <span class="timeline-seq">#{{ entry.stepIdx + 1 }}</span>
                    <span class="timeline-ts">{{ entry.executedAt }}</span>
                    <el-tag
                      size="small"
                      :type="entry.status === 'error' ? 'danger' : 'success'"
                      style="margin-left: auto"
                    >{{ entry.status === 'error' ? '失败' : '成功' }}</el-tag>
                  </div>

                  <div class="timeline-screenshots">
                    <div class="timeline-shot-wrap">
                      <div class="timeline-shot-label">操作前</div>
                      <img
                        v-if="entry.beforeImg"
                        :src="`data:image/jpeg;base64,${entry.beforeImg}`"
                        class="timeline-shot clickable"
                        title="点击查看高清原图"
                        @click="openImage(entry, 'before')"
                      />
                      <div v-else class="timeline-shot-empty">—</div>
                    </div>
                    <div class="timeline-shot-wrap">
                      <div class="timeline-shot-label">操作后</div>
                      <img
                        v-if="entry.afterImg"
                        :src="`data:image/jpeg;base64,${entry.afterImg}`"
                        class="timeline-shot clickable"
                        title="点击查看高清原图"
                        @click="openImage(entry, 'after')"
                      />
                      <div v-else class="timeline-shot-empty">
                        {{ entry._afterPending ? '…' : '—' }}
                      </div>
                    </div>
                  </div>

                  <div class="timeline-step-info">
                    <span class="timeline-action">{{ entry.actionType }}</span>
                    <span class="timeline-params">{{ entry.params }}</span>
                  </div>
                  <div class="timeline-log-line">
                    执行步骤:[{{ entry.stepIdx + 1 }}]【{{ entry.actionType }}】{{ entry.params }}
                    Action_Parameter&#123;durationMs:{{ entry.durationMs }}&#125;
                  </div>
                  <div
                    v-if="entry.source === 'replay' && entry.debugLog && entry.debugLog.length"
                    class="timeline-debug-log"
                  >
                    <div
                      v-for="(line, li) in entry.debugLog"
                      :key="li"
                      class="timeline-debug-line"
                      :class="{
                        'dbg-ok':   line.startsWith('✅'),
                        'dbg-warn': line.startsWith('⚠'),
                        'dbg-err':  line.startsWith('❌'),
                      }"
                    >{{ line }}</div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </el-tab-pane>

        <!-- Tab 3: 设备配置 -->
        <el-tab-pane label="设备配置" name="config">
          <div class="section">
            <div class="section-header">
              <span class="section-title">视频流参数</span>
            </div>

            <div class="config-row">
              <span class="config-label">分辨率</span>
              <el-select v-model="deviceConfig.maxSize" style="width: 180px">
                <el-option :value="720" label="720p" />
                <el-option :value="1080" label="1080p" />
                <el-option :value="1440" label="1440p (2K)" />
                <el-option :value="2160" label="2160p (4K)" />
                <el-option :value="0" label="原生分辨率" />
              </el-select>
            </div>
            <div class="config-hint" v-if="deviceConfig.maxSize > 0 && selectedDevice">
              设备原生 {{ selectedDevice.resolutionW }}x{{ selectedDevice.resolutionH }}，
              最长边限制为 {{ deviceConfig.maxSize }}px
            </div>
            <div class="config-hint" v-else-if="selectedDevice">
              使用设备原生分辨率 {{ selectedDevice.resolutionW }}x{{ selectedDevice.resolutionH }}
            </div>

            <div class="config-row" style="margin-top: 12px">
              <span class="config-label">最大帧率</span>
              <el-select v-model="deviceConfig.maxFps" style="width: 180px">
                <el-option :value="15" label="15 fps" />
                <el-option :value="30" label="30 fps" />
                <el-option :value="60" label="60 fps" />
              </el-select>
            </div>

            <el-divider style="margin: 12px 0" />

            <div class="section-header">
              <span class="section-title">当前连接信息</span>
            </div>
            <div class="config-info" v-if="selectedDevice">
              <div class="info-item">
                <span class="info-label">设备</span>
                <span>{{ selectedDevice.brand }} {{ selectedDevice.model }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">分辨率</span>
                <span>{{ selectedDevice.resolutionW }} x {{ selectedDevice.resolutionH }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">系统</span>
                <span>Android {{ selectedDevice.version }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">udid</span>
                <span style="font-family: monospace; font-size: 12px">{{ selectedDevice.udid }}</span>
              </div>
            </div>
            <el-empty v-else description="请先选择设备" :image-size="60" />
          </div>
        </el-tab-pane>

      </el-tabs>
    </div>

    <!-- ── Image zoom dialog ──────────────────────────────────────── -->
    <el-dialog
      v-model="dialogVisible"
      title="步骤截图"
      width="min(90vw, 540px)"
      :show-close="true"
      @closed="onDialogClose"
    >
      <div class="dialog-img-wrap">
        <el-icon v-if="dialogLoading" class="dialog-loading"><Loading /></el-icon>
        <img
          v-else-if="dialogImgSrc"
          :src="dialogImgSrc"
          class="dialog-img"
        />
      </div>
    </el-dialog>

    <!-- ── Assertion generation dialog ───────────────────────────── -->
    <el-dialog
      v-model="assertionDialogVisible"
      title="生成断言"
      width="min(92vw, 680px)"
      :close-on-click-modal="false"
    >
      <div style="max-height: 60vh; overflow-y: auto; padding-right: 4px">
        <div
          v-for="(candidate, ci) in assertionCandidates"
          :key="ci"
          style="margin-bottom: 20px"
        >
          <div style="font-weight: 600; margin-bottom: 8px; color: #303133">
            步骤 {{ candidate.stepIndex + 1 }}: {{ candidate.stepDesc }}
          </div>
          <div style="display: flex; gap: 12px; align-items: flex-start">
            <img
              :src="`data:image/jpeg;base64,${candidate.afterImg}`"
              style="width: 100px; flex-shrink: 0; border-radius: 4px; border: 1px solid #dcdfe6"
            />
            <div v-if="candidate.texts.length > 0" style="flex: 1">
              <el-checkbox
                v-for="(item, ti) in candidate.texts"
                :key="ti"
                v-model="item.selected"
                style="display: block; margin-bottom: 4px"
              >{{ item.text }}</el-checkbox>
            </div>
            <div v-else style="flex: 1; color: #909399; font-size: 13px; padding-top: 4px">
              未检测到文字，跳过
            </div>
          </div>
        </div>
        <div
          v-if="assertionCandidates.length === 0"
          style="text-align: center; color: #909399; padding: 20px"
        >
          没有可生成断言的步骤（需要步骤有操作后截图）
        </div>
      </div>
      <template #footer>
        <el-button @click="assertionDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="applyAssertions">确认生成</el-button>
      </template>
    </el-dialog>

  </div>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import { Loading } from '@element-plus/icons-vue'
import MasterScreen from '../components/MasterScreen.vue'
import type { Device, RecordedStep, ReplayScript } from '../types'
import type { GestureEvent } from '../composables/useGesture'
import type { ScrcpyConfig } from '../composables/useScrcpy'
import { useDeviceConfig } from '../composables/useDeviceConfig'
import { fetchDevices, getScreenshot, touchEvent, inputText, sendKeyEvent } from '../api/devices'
import { nearestText, scanAll } from '../api/ocr'
import { listScripts, createScript, startReplay, getStepImage } from '../api/replay'

// ── Types ──────────────────────────────────────────────────────────────────

interface StepLogEntry {
  stepIdx:     number
  actionType:  string
  params:      string
  status:      'ok' | 'error'
  durationMs:  number
  executedAt:  string
  beforeImg:   string
  afterImg:    string
  source:      'replay' | 'record'
  debugLog?:   string[]
  _afterPending?: boolean
}

// ── Device & stream ────────────────────────────────────────────────────────

const onlineDevices   = ref<Device[]>([])
const selectedUdid    = ref<string>('')
const masterScreenRef = ref<{ captureFrame: () => string | null } | null>(null)
const timelineRef     = ref<HTMLElement | null>(null)

const selectedDevice = computed(() =>
  onlineDevices.value.find(d => d.udid === selectedUdid.value)
)

// ── Device config ──────────────────────────────────────────────────────────
const deviceConfig = useDeviceConfig()
const currentFps = ref(0)

const scrcpyConfig = computed<ScrcpyConfig>(() => ({
  maxSize: deviceConfig.maxSize,
  maxFps: deviceConfig.maxFps,
}))

// Poll MasterScreen's fps ref every 500ms since it lives inside the child component
let fpsPollTimer: ReturnType<typeof setInterval> | null = null
function startFpsPoll() {
  stopFpsPoll()
  fpsPollTimer = setInterval(() => {
    const fpsVal = (masterScreenRef.value as any)?.fps
    if (fpsVal != null) currentFps.value = fpsVal
  }, 500)
}
function stopFpsPoll() {
  if (fpsPollTimer) { clearInterval(fpsPollTimer); fpsPollTimer = null }
  currentFps.value = 0
}

// ── Recording ──────────────────────────────────────────────────────────────

type RecordedStepUI = RecordedStep & { _identifying?: boolean; _beforeImg?: string; _afterImg?: string }

const recordMode     = ref(false)
const recordedSteps  = ref<RecordedStepUI[]>([])
const saveScriptName = ref('')
const savingScript   = ref(false)
const textToSend     = ref('')

// Android keycodes: 音量+ 24 / 音量- 25 / HOME 3 / 返回 4 / 菜单 82
const HOTKEYS: { label: string; code: number }[] = [
  { label: '音量+', code: 24 },
  { label: '音量-', code: 25 },
  { label: 'HOME',  code: 3 },
  { label: '返回',  code: 4 },
  { label: '菜单',  code: 82 },
]

let touchDownX      = 0
let touchDownY      = 0
let recordBeforeImg = ''
const SWIPE_THRESHOLD   = 0.02
const LONG_PRESS_THRESHOLD_MS = 500
const LONG_PRESS_MAX_DIST     = 0.02
const WAIT_THRESHOLD_MS = 3000
let lastActionTime = 0

// ── Assertion generation ───────────────────────────────────────────────────

interface AssertionCandidate {
  stepIndex: number
  stepDesc:  string
  afterImg:  string
  texts:     { text: string; selected: boolean }[]
}

const assertionCandidates    = ref<AssertionCandidate[]>([])
const assertionDialogVisible = ref(false)
const generatingAssertions   = ref(false)

function maybeInsertWait() {
  const now = Date.now()
  if (lastActionTime > 0) {
    const gap = now - lastActionTime
    if (gap > WAIT_THRESHOLD_MS) {
      const waitMs = Math.round(gap / 100) * 100
      recordedSteps.value.push({ type: 'WAIT', hintX: 0, hintY: 0, durationMs: waitMs })
      pushRecordLog({
        stepIdx:    stepLogs.value.length,
        actionType: 'Wait',
        params:     `ms:${waitMs}`,
        status:     'ok',
        durationMs: waitMs,
        executedAt: new Date().toLocaleTimeString(),
        beforeImg:  '',
        afterImg:   '',
        source:     'record',
      })
    }
  }
  lastActionTime = now
}

function onRecordModeChange() {
  lastActionTime = 0
}

function clearSteps() {
  recordedSteps.value = []
}

async function handleKeyEvent(keyCode: number, label: string) {
  if (!selectedUdid.value) return
  sendKeyEvent(selectedUdid.value, keyCode)
  if (!recordMode.value) return
  maybeInsertWait()
  recordedSteps.value.push({ type: 'KEY_EVENT', hintX: 0, hintY: 0, keyCode })
  pushRecordLog({
    stepIdx:    stepLogs.value.length,
    actionType: 'KeyEvent',
    params:     `${label} (${keyCode})`,
    status:     'ok',
    durationMs: 0,
    executedAt: new Date().toLocaleTimeString(),
    beforeImg:  '',
    afterImg:   '',
    source:     'record',
  })
}

async function handleSendText() {
  const text = textToSend.value
  if (!text || !selectedUdid.value) return
  inputText(selectedUdid.value, text)
  textToSend.value = ''
  if (!recordMode.value) return
  maybeInsertWait()
  recordedSteps.value.push({ type: 'INPUT_EVENT', hintX: 0, hintY: 0, inputText: text })
  pushRecordLog({
    stepIdx:    stepLogs.value.length,
    actionType: 'Input',
    params:     `text:${text}`,
    status:     'ok',
    durationMs: 0,
    executedAt: new Date().toLocaleTimeString(),
    beforeImg:  '',
    afterImg:   '',
    source:     'record',
  })
}

async function openAssertionDialog() {
  generatingAssertions.value = true
  try {
    const eligible = recordedSteps.value
      .map((step, idx) => ({ step, idx }))
      .filter(({ step }) => !!step._afterImg && step.type !== 'WAIT' && step.type !== 'ASSERT'
                            && step.type !== 'INPUT_EVENT' && step.type !== 'KEY_EVENT')

    const results = await Promise.all(
      eligible.map(({ step }) => scanAll(step._afterImg!).catch(() => ({ items: [] })))
    )

    const candidates: AssertionCandidate[] = eligible.map(({ step, idx }, i) => ({
      stepIndex: idx,
      stepDesc:  describeStep(step),
      afterImg:  step._afterImg!,
      texts:     results[i].items
        .filter(item => item.y >= 0.08 && item.y <= 0.92)
        .map(item => ({ text: item.text, selected: true })),
    }))

    assertionCandidates.value    = candidates
    assertionDialogVisible.value = true
  } finally {
    generatingAssertions.value = false
  }
}

function applyAssertions() {
  const sorted = [...assertionCandidates.value]
    .filter(c => c.texts.some(t => t.selected))
    .sort((a, b) => b.stepIndex - a.stepIndex)   // reverse order to preserve indices

  for (const candidate of sorted) {
    const selectedTexts = candidate.texts
      .filter(t => t.selected)
      .map(t => t.text)
    const assertStep: RecordedStepUI = {
      type:        'ASSERT',
      hintX:       0,
      hintY:       0,
      assertTexts: selectedTexts,
    }
    recordedSteps.value.splice(candidate.stepIndex + 1, 0, assertStep)
  }
  assertionDialogVisible.value = false
}

async function handleGesture(event: GestureEvent) {
  if (!selectedUdid.value) return

  // ── Dispatch to device (mirrors ConsoleView real-time forwarding) ──────────
  if (event.type === 'TOUCH_DOWN') {
    touchDownX = event.x
    touchDownY = event.y
    if (recordMode.value) {
      recordBeforeImg = masterScreenRef.value?.captureFrame() ?? ''
    }
    touchEvent(selectedUdid.value, 'TOUCH_DOWN', event.x, event.y)
    return
  }

  if (event.type === 'TOUCH_MOVE') {
    // Forward in real-time for sendevent mode; in fallback mode this updates
    // the last position so TOUCH_UP knows the correct swipe endpoint.
    touchEvent(selectedUdid.value, 'TOUCH_MOVE', event.x, event.y)
    return
  }

  if (event.type !== 'TOUCH_UP') return

  // Await a final MOVE at the release position so fallback mode has the
  // correct endpoint before UP fires the adb swipe command.
  const holdDuration = event.duration ?? 0
  await touchEvent(selectedUdid.value, 'TOUCH_MOVE', event.x, event.y)
  // Pass holdDuration so fallback can use `input swipe x y x y dur` with the
  // actual hold time — this is what enables long press detection (≥500ms).
  touchEvent(selectedUdid.value, 'TOUCH_UP', event.x, event.y, holdDuration)

  // ── Recording (classification only, dispatch already done above) ──────────
  if (!recordMode.value) return

  const dx   = event.x - touchDownX
  const dy   = event.y - touchDownY
  const dist = Math.sqrt(dx * dx + dy * dy)

  if (dist > SWIPE_THRESHOLD) {
    maybeInsertWait()
    const stepIdx = recordedSteps.value.length
    recordedSteps.value.push({
      type: 'SWIPE', hintX: touchDownX, hintY: touchDownY,
      x2: event.x, y2: event.y, durationMs: 300,
    })
    const logIdx = stepLogs.value.length
    pushRecordLog({
      stepIdx:    logIdx,
      actionType: 'Swipe',
      params:     `(${pct(touchDownX)},${pct(touchDownY)})→(${pct(event.x)},${pct(event.y)})`,
      status:     'ok',
      durationMs: 300,
      executedAt: new Date().toLocaleTimeString(),
      beforeImg:  recordBeforeImg,
      afterImg:   '',
      source:     'record',
      _afterPending: true,
    })
    setTimeout(() => {
      const after = masterScreenRef.value?.captureFrame() ?? ''
      if (stepLogs.value[logIdx]) {
        stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
      }
      if (recordedSteps.value[stepIdx]) {
        recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _afterImg: after }
      }
    }, 1200)
  } else if (holdDuration >= LONG_PRESS_THRESHOLD_MS && dist < LONG_PRESS_MAX_DIST) {
    maybeInsertWait()
    const stepIdx = recordedSteps.value.length
    recordedSteps.value.push({
      type: 'LONG_PRESS', hintX: event.x, hintY: event.y, durationMs: holdDuration,
    })
    const logIdx = stepLogs.value.length
    pushRecordLog({
      stepIdx:    logIdx,
      actionType: 'LongPress',
      params:     `(${pct(event.x)},${pct(event.y)}) ${holdDuration}ms`,
      status:     'ok',
      durationMs: holdDuration,
      executedAt: new Date().toLocaleTimeString(),
      beforeImg:  recordBeforeImg,
      afterImg:   '',
      source:     'record',
      _afterPending: true,
    })
    setTimeout(() => {
      const after = masterScreenRef.value?.captureFrame() ?? ''
      if (stepLogs.value[logIdx]) {
        stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
      }
      if (recordedSteps.value[stepIdx]) {
        recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _afterImg: after }
      }
    }, 1200)
  } else {
    identifyAndRecord(event.x, event.y, recordBeforeImg)
  }
}

async function identifyAndRecord(hintX: number, hintY: number, beforeImg: string) {
  maybeInsertWait()

  const stepIdx = recordedSteps.value.length
  recordedSteps.value.push({
    type: 'SWIPE', hintX, hintY, x2: hintX, y2: hintY, durationMs: 100,
    _identifying: true, _beforeImg: beforeImg,
  } as RecordedStepUI)

  const logIdx = stepLogs.value.length
  pushRecordLog({
    stepIdx:    logIdx,
    actionType: 'Click',
    params:     `(${pct(hintX)},${pct(hintY)})`,
    status:     'ok',
    durationMs: 0,
    executedAt: new Date().toLocaleTimeString(),
    beforeImg,
    afterImg:   '',
    source:     'record',
    _afterPending: true,
  })

  setTimeout(() => {
    const after = masterScreenRef.value?.captureFrame() ?? ''
    if (stepLogs.value[logIdx]) {
      stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
    }
    if (recordedSteps.value[stepIdx]) {
      recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _afterImg: after }
    }
  }, 1200)

  try {
    const frame = masterScreenRef.value?.captureFrame()
    const img   = frame ?? await getScreenshot(selectedUdid.value)
    const res   = await nearestText(img, hintX, hintY)
    if (res.found) {
      const existing = recordedSteps.value[stepIdx]
      recordedSteps.value[stepIdx] = { type: 'TAP_TEXT', textTarget: res.text, hintX, hintY, _beforeImg: beforeImg, _afterImg: existing?._afterImg }
      if (stepLogs.value[logIdx]) {
        stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], params: `text:${res.text}` }
      }
    } else {
      recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _identifying: false }
    }
  } catch {
    if (recordedSteps.value[stepIdx]) {
      recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _identifying: false }
    }
  }
}

async function toggleStepType(index: number) {
  const step = recordedSteps.value[index]
  if (!step || step._identifying) return

  if (step.type === 'TAP_TEXT') {
    // TAP_TEXT → coordinate tap
    recordedSteps.value[index] = {
      type: 'SWIPE', hintX: step.hintX, hintY: step.hintY,
      x2: step.hintX, y2: step.hintY, durationMs: 100,
      _beforeImg: step._beforeImg,
    }
  } else if (step.type === 'SWIPE' && step.x2 === step.hintX && step.y2 === step.hintY) {
    // coordinate tap → re-run OCR → TAP_TEXT
    recordedSteps.value[index] = { ...step, _identifying: true }
    try {
      const img = step._beforeImg || masterScreenRef.value?.captureFrame() || await getScreenshot(selectedUdid.value)
      const res = await nearestText(img, step.hintX, step.hintY)
      if (res.found) {
        recordedSteps.value[index] = {
          type: 'TAP_TEXT', textTarget: res.text,
          hintX: step.hintX, hintY: step.hintY,
          _beforeImg: step._beforeImg,
        }
      } else {
        ElMessage.warning('未识别到文字，保持坐标点击')
        recordedSteps.value[index] = { ...step, _identifying: false }
      }
    } catch {
      recordedSteps.value[index] = { ...step, _identifying: false }
    }
  }
}

function pct(v: number) { return `${(v * 100).toFixed(0)}%` }

function describeStep(step: RecordedStep): string {
  if (step.type === 'ASSERT')     return `断言: ${(step.assertTexts ?? []).join(' / ')}`
  if (step.type === 'TAP_TEXT')   return `点击 "${step.textTarget}"`
  if (step.type === 'SWIPE') {
    if (step.x2 === step.hintX && step.y2 === step.hintY)
      return `点击坐标 (${pct(step.hintX)}, ${pct(step.hintY)})`
    return `滑动 (${pct(step.hintX)},${pct(step.hintY)}) → (${pct(step.x2!)},${pct(step.y2!)})`
  }
  if (step.type === 'LONG_PRESS') return `长按 (${pct(step.hintX)}, ${pct(step.hintY)}) ${step.durationMs}ms`
  if (step.type === 'WAIT')        return `等待 ${((step.durationMs ?? 0) / 1000).toFixed(1)}s`
  if (step.type === 'KEY_EVENT')   return `按键 ${step.keyCode}`
  if (step.type === 'INPUT_EVENT') return `输入 "${step.inputText}"`
  return step.type
}

function removeAssertText(stepIdx: number, textIdx: number) {
  const step = recordedSteps.value[stepIdx]
  if (!step?.assertTexts) return
  step.assertTexts.splice(textIdx, 1)
  if (step.assertTexts.length === 0) {
    recordedSteps.value.splice(stepIdx, 1)
  }
}

async function handleSave() {
  if (!saveScriptName.value || !selectedUdid.value || recordedSteps.value.length === 0) return
  savingScript.value = true
  try {
    await createScript({
      name:       saveScriptName.value,
      deviceUdid: selectedUdid.value,
      steps: recordedSteps.value.map(({ _identifying, _beforeImg, _afterImg, ...s }) => ({
        type:        s.type,
        textTarget:  s.textTarget,
        imageTpl:    s.imageTpl,
        hintX:       s.hintX,
        hintY:       s.hintY,
        x2:          s.x2 ?? s.hintX,
        y2:          s.y2 ?? s.hintY,
        durationMs:  s.durationMs ?? 300,
        keyCode:     s.keyCode,
        inputText:   s.inputText,
        assertTexts: s.assertTexts,
      })),
    })
    ElMessage.success('脚本已保存')
    recordedSteps.value = []
    saveScriptName.value = ''
    recordMode.value = false
    await loadScripts()
  } catch {
    ElMessage.error('保存失败')
  } finally {
    savingScript.value = false
  }
}

// ── Step log timeline ──────────────────────────────────────────────────────

const stepLogs = ref<StepLogEntry[]>([])

function pushRecordLog(entry: StepLogEntry) {
  stepLogs.value.push(entry)
  nextTick(scrollToBottom)
}

function scrollToBottom() {
  if (timelineRef.value) {
    timelineRef.value.scrollTop = timelineRef.value.scrollHeight
  }
}

// ── Image zoom dialog ────────────────────────────────────────────────────────

const dialogVisible = ref(false)
const dialogLoading = ref(false)
const dialogImgSrc  = ref('')

async function openImage(entry: StepLogEntry, side: 'before' | 'after') {
  const thumbB64 = side === 'before' ? entry.beforeImg : entry.afterImg
  if (!thumbB64) return

  dialogVisible.value = true
  dialogLoading.value = true
  dialogImgSrc.value  = ''

  try {
    if (entry.source === 'record') {
      // Canvas frames are already full-res — show the b64 directly
      dialogImgSrc.value = `data:image/jpeg;base64,${thumbB64}`
    } else {
      // Replay mode: fetch original PNG from backend
      dialogImgSrc.value = await getStepImage(currentRunId.value, entry.stepIdx, side)
    }
  } catch {
    ElMessage.error('图片加载失败')
    dialogVisible.value = false
  } finally {
    dialogLoading.value = false
  }
}

function onDialogClose() {
  if (dialogImgSrc.value.startsWith('blob:')) {
    URL.revokeObjectURL(dialogImgSrc.value)
  }
  dialogImgSrc.value = ''
}

// ── Replay ─────────────────────────────────────────────────────────────────

const scripts              = ref<ReplayScript[]>([])
const loadingScripts       = ref(false)
const replayScriptId       = ref<number | null>(null)
const replayTargetUdid     = ref<string>('')
const replayRunning        = ref(false)
const replayTotalSteps     = ref(0)
const replayCompletedSteps = ref(0)
const currentRunId         = ref('')
const activeTab            = ref('control')

let eventSource: EventSource | null = null

const progressPct = computed(() => {
  if (replayTotalSteps.value === 0) return 0
  return Math.round(
    Math.min(replayCompletedSteps.value, replayTotalSteps.value)
    / replayTotalSteps.value * 100
  )
})

async function loadScripts() {
  loadingScripts.value = true
  try { scripts.value = await listScripts() }
  finally { loadingScripts.value = false }
}

async function handleReplay() {
  if (!replayScriptId.value || !replayTargetUdid.value) return
  stepLogs.value             = []
  replayCompletedSteps.value = 0
  replayTotalSteps.value     = 0
  replayRunning.value        = true

  try {
    const { runId } = await startReplay(replayScriptId.value, replayTargetUdid.value)
    currentRunId.value = runId
    activeTab.value    = 'log'   // auto-switch to log tab
    connectSse(runId)
  } catch {
    ElMessage.error('回放启动失败')
    replayRunning.value = false
  }
}

function connectSse(runId: string) {
  if (eventSource) { eventSource.close(); eventSource = null }

  eventSource = new EventSource(`/api/replay/run/${encodeURIComponent(runId)}/stream`)

  eventSource.addEventListener('step', (e: MessageEvent) => {
    const data = JSON.parse(e.data) as {
      runId: string; stepIdx: number; actionType: string; params: string
      status: string; durationMs: number; executedAt: string
      beforeImg: string; afterImg: string; debugLog?: string[]
    }
    stepLogs.value.push({
      stepIdx:    data.stepIdx,
      actionType: data.actionType,
      params:     data.params,
      status:     data.status as 'ok' | 'error',
      durationMs: data.durationMs,
      executedAt: data.executedAt,
      beforeImg:  data.beforeImg,
      afterImg:   data.afterImg,
      debugLog:   data.debugLog,
      source:     'replay',
    })
    replayCompletedSteps.value = data.stepIdx + 1
    if (data.stepIdx + 1 > replayTotalSteps.value) {
      replayTotalSteps.value = data.stepIdx + 1
    }
    nextTick(scrollToBottom)
  })

  eventSource.addEventListener('done', () => {
    replayRunning.value = false
    eventSource?.close()
    eventSource = null
    ElMessage.success('回放完成')
  })

  eventSource.onerror = () => {
    replayRunning.value = false
    eventSource?.close()
    eventSource = null
  }
}

// ── Lifecycle ──────────────────────────────────────────────────────────────

onMounted(async () => {
  try {
    const devices = await fetchDevices()
    onlineDevices.value = devices.filter(d => d.status === 'online')
    if (onlineDevices.value.length > 0) selectedUdid.value = onlineDevices.value[0].udid
  } catch (e) {
    console.error('[RecordView] fetchDevices failed', e)
  }
  await loadScripts()
  startFpsPoll()
})

onUnmounted(() => {
  stopFpsPoll()
  if (eventSource) { eventSource.close(); eventSource = null }
})
</script>

<style scoped>
.record-view {
  display: flex;
  height: calc(100vh - 48px);
  gap: 16px;
  overflow: hidden;
}

/* ── Left panel ── */
.stream-panel {
  display: flex;
  flex-direction: column;
  width: 50%;
  min-width: 320px;
  gap: 8px;
}
.device-select-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.canvas-area {
  flex: 1;
  overflow: hidden;
  background: #000;
  border-radius: 6px;
}
.hotkey-bar {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  flex-shrink: 0;
}
.hotkey-bar :deep(.el-button + .el-button) { margin-left: 0; }
.fps-display {
  font-size: 12px;
  font-weight: 500;
  color: #4ade80;
  background: rgba(74, 222, 128, 0.1);
  border: 1px solid rgba(74, 222, 128, 0.2);
  border-radius: 6px;
  padding: 3px 10px;
  font-family: monospace;
}

/* ── Right panel ── */
.control-panel {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
  overflow: hidden;
}

/* Tabs fill the control panel; content area scrolls */
.control-tabs {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}
.control-tabs :deep(.el-tabs__content) {
  flex: 1;
  overflow-y: auto;
  min-height: 0;
}
.control-tabs :deep(.el-tab-pane) {
  height: 100%;
}

.section { flex-shrink: 0; }

/* Log tab pane is a flex column so the timeline can grow to fill space */
.log-tab-pane {
  height: 100%;
}
.log-section {
  height: 100%;
  display: flex;
  flex-direction: column;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  gap: 8px;
  flex-shrink: 0;
}
.section-title {
  font-size: 14px;
  font-weight: 600;
  color: #a78bfa;
}
.log-progress-text {
  font-size: 12px;
  color: #64748b;
  margin-left: auto;
}

/* ── Recorded steps list ── */
.steps-list {
  max-height: 200px;
  overflow-y: auto;
  border: 1px solid #1e293b;
  border-radius: 4px;
  padding: 8px;
  margin-bottom: 10px;
  background: #0c1527;
}
.empty-hint {
  color: #475569;
  font-size: 12px;
  padding: 8px 0;
  text-align: center;
}
.step-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  border-bottom: 1px solid #1e293b;
  font-size: 13px;
}
.step-item:last-child { border-bottom: none; }
.step-identifying { opacity: 0.6; }
.step-desc {
  flex: 1;
  color: #cbd5e1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.step-ocr-hint { font-size: 11px; color: #64748b; flex-shrink: 0; }
.step-toggle-btn {
  flex-shrink: 0;
  padding: 1px 5px;
  font-size: 10px;
  color: #64748b;
  background: transparent;
  border: 1px solid #334155;
  border-radius: 3px;
  cursor: pointer;
  line-height: 1.4;
  transition: color 0.15s, border-color 0.15s;
}
.step-toggle-btn:hover {
  color: #a78bfa;
  border-color: #a78bfa;
}
.save-bar { display: flex; align-items: center; gap: 8px; }
.input-bar { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }

/* ── Timeline ── */
.timeline {
  flex: 1;
  overflow-y: auto;
  padding-right: 4px;
  min-height: 0;
}
.timeline-entry {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}
.timeline-left {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 14px;
  flex-shrink: 0;
}
.timeline-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex-shrink: 0;
  margin-top: 8px;
}
.timeline-dot.ok     { background: #4ade80; }
.timeline-dot.error  { background: #f87171; }
.timeline-dot.record { background: #60a5fa; }
.timeline-line {
  flex: 1;
  width: 2px;
  background: #1e293b;
  min-height: 16px;
}
.timeline-card {
  flex: 1;
  background: #0c1527;
  border: 1px solid #1e293b;
  border-radius: 6px;
  padding: 8px 10px;
  margin-bottom: 10px;
  font-size: 12px;
  min-width: 0;
}
.timeline-card-header {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}
.timeline-seq  { color: #a78bfa; font-weight: 600; }
.timeline-ts   { color: #64748b; }

/* ── Screenshots ── */
.timeline-screenshots {
  display: flex;
  gap: 8px;
  margin-bottom: 6px;
}
.timeline-shot-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}
.timeline-shot-label {
  font-size: 10px;
  color: #475569;
}
.timeline-shot {
  width: 52px;
  height: 92px;
  object-fit: cover;
  border-radius: 3px;
  border: 1px solid #1e293b;
}
.timeline-shot.clickable {
  cursor: zoom-in;
  transition: border-color 0.15s;
}
.timeline-shot.clickable:hover {
  border-color: #a78bfa;
}
.timeline-shot-empty {
  width: 52px;
  height: 92px;
  background: #0a1020;
  border-radius: 3px;
  border: 1px solid #1e293b;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #334155;
  font-size: 18px;
}

/* ── Step info ── */
.timeline-step-info { color: #cbd5e1; margin-bottom: 4px; }
.timeline-action {
  font-weight: 600;
  color: #a78bfa;
  margin-right: 4px;
}
.timeline-params { color: #94a3b8; }
.timeline-log-line {
  color: #475569;
  font-family: monospace;
  font-size: 11px;
  word-break: break-all;
}
.timeline-debug-log {
  margin-top: 6px;
  padding: 6px 8px;
  background: #0f172a;
  border-radius: 4px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.timeline-debug-line {
  font-family: monospace;
  font-size: 11px;
  color: #94a3b8;
  word-break: break-all;
  white-space: pre-wrap;
}
.timeline-debug-line.dbg-ok   { color: #4ade80; }
.timeline-debug-line.dbg-warn { color: #fb923c; }
.timeline-debug-line.dbg-err  { color: #f87171; }

/* ── Image zoom dialog ── */
.dialog-img-wrap {
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 200px;
}
.dialog-img {
  max-width: 100%;
  max-height: 80vh;
  border-radius: 4px;
}
.dialog-loading {
  font-size: 32px;
  color: #a78bfa;
  animation: spin 1s linear infinite;
}
@keyframes spin {
  from { transform: rotate(0deg); }
  to   { transform: rotate(360deg); }
}

/* ── Device config tab ── */
.config-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 6px;
}
.config-label {
  font-size: 13px;
  color: #94a3b8;
  min-width: 60px;
}
.config-hint {
  font-size: 12px;
  color: #64748b;
  margin-bottom: 4px;
}
.config-info { margin-top: 4px; }
.info-item {
  display: flex;
  justify-content: space-between;
  padding: 4px 0;
  font-size: 13px;
  color: #cbd5e1;
}
.info-label { color: #64748b; }
</style>

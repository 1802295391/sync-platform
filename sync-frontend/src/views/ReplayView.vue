<template>
  <div style="padding: 24px">
    <el-tabs v-model="activeTab" type="border-card" style="background: transparent">

      <!-- ══════════════════════ Tab 1: Scripts ══════════════════════════════ -->
      <el-tab-pane label="回放脚本" name="scripts">
        <div class="toolbar">
          <el-button @click="loadScripts" :loading="loading" size="small" :icon="Refresh">刷新</el-button>
          <el-date-picker
            v-model="scriptDateRange"
            type="daterange"
            value-format="YYYY-MM-DD"
            range-separator="→"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            size="small"
            clearable
            style="width: 240px"
          />
          <span class="toolbar-spacer" />
          <span v-if="selectedScripts.length" class="sel-hint">已选 {{ selectedScripts.length }} 项</span>
          <el-button
            type="danger"
            size="small"
            plain
            :icon="Delete"
            :disabled="selectedScripts.length === 0"
            @click="handleBatchDeleteScripts"
          >批量删除</el-button>
        </div>

        <el-empty v-if="!loading && filteredScripts.length === 0" description="暂无脚本，请在控制台录制" />

        <el-table
          v-else
          ref="scriptTableRef"
          class="pretty-table"
          :data="filteredScripts"
          row-key="id"
          stripe
          style="width: 100%"
          @selection-change="onScriptSelectionChange"
        >
          <el-table-column type="selection" width="46" reserve-selection />
          <el-table-column prop="id" label="ID" width="72" />
          <el-table-column prop="name" label="脚本名称" min-width="160" show-overflow-tooltip />
          <el-table-column prop="deviceUdid" label="录制设备" min-width="140" show-overflow-tooltip />
          <el-table-column prop="createdAt" label="创建时间" width="180" />
          <el-table-column label="操作" width="340">
            <template #default="{ row }">
              <el-button
                size="small" text type="primary"
                @click="openStepsPreview(row)"
              >编辑步骤</el-button>
              <el-select
                v-model="targetUdids[row.id]"
                placeholder="选择回放设备"
                size="small"
                style="width: 140px; margin-right: 8px"
              >
                <el-option
                  v-for="d in onlineDevices"
                  :key="d.udid"
                  :label="d.model || d.udid"
                  :value="d.udid"
                />
              </el-select>
              <el-input-number
                v-model="repeatCounts[row.id]"
                :min="1"
                :max="100"
                size="small"
                style="width: 80px; margin-right: 8px"
                controls-position="right"
              />
              <el-button
                type="primary"
                size="small"
                :disabled="!targetUdids[row.id]"
                :loading="replayingId === row.id"
                @click="handleReplay(row.id)"
              >
                回放
              </el-button>
              <el-button
                type="danger"
                size="small"
                style="margin-left: 4px"
                @click="handleDelete(row.id)"
              >
                删除
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- ══════════════════════ Tab 2: Tasks ═══════════════════════════════ -->
      <el-tab-pane label="回放记录" name="tasks">
        <div class="toolbar">
          <el-button @click="loadTasks" :loading="tasksLoading" size="small" :icon="Refresh">刷新</el-button>
          <el-date-picker
            v-model="taskDateRange"
            type="daterange"
            value-format="YYYY-MM-DD"
            range-separator="→"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            size="small"
            clearable
            style="width: 240px"
          />
          <span class="toolbar-spacer" />
          <span v-if="selectedTasks.length" class="sel-hint">已选 {{ selectedTasks.length }} 项</span>
          <el-button
            type="danger"
            size="small"
            plain
            :icon="Delete"
            :disabled="selectedTasks.length === 0"
            @click="handleBatchDeleteTasks"
          >批量删除</el-button>
        </div>

        <el-empty v-if="!tasksLoading && filteredTasks.length === 0" description="暂无回放记录" />

        <el-table
          v-else
          ref="taskTableRef"
          class="pretty-table"
          :data="filteredTasks"
          stripe
          style="width: 100%"
          row-key="runId"
          :expand-row-keys="expandedRows"
          @expand-change="onExpandChange"
          @selection-change="onTaskSelectionChange"
        >
          <el-table-column type="selection" width="46" reserve-selection />
          <!-- Expand -->
          <el-table-column type="expand">
            <template #default="{ row }">
              <div class="rounds-panel">
                <div v-if="roundsMap[row.runId] === undefined" class="rounds-loading">
                  <el-icon class="spin"><Loading /></el-icon> 加载中…
                </div>
                <div v-else-if="roundsMap[row.runId].length === 0" class="rounds-empty">暂无轮次数据</div>
                <div v-else class="rounds-list">
                  <div
                    v-for="r in roundsMap[row.runId]"
                    :key="r.roundIdx"
                    class="round-row"
                  >
                    <span class="round-idx">第 {{ r.roundIdx + 1 }} 轮</span>
                    <span :class="['round-badge', `round-badge--${r.status}`]">
                      <el-icon v-if="r.status === 'running'" class="spin" style="margin-right:4px"><Loading /></el-icon>
                      {{ roundStatusLabel(r.status) }}
                    </span>
                    <span v-if="r.failReason" class="round-fail">{{ r.failReason }}</span>
                    <span class="round-time">{{ formatDuration(r.startedAt, r.finishedAt) }}</span>
                  </div>
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column prop="scriptName" label="脚本" />
          <el-table-column prop="targetUdid" label="设备" width="160" />
          <el-table-column label="次数" width="80">
            <template #default="{ row }">
              <span style="color:#94a3b8">{{ row.passedRounds + row.failedRounds }}/{{ row.repeatCount }}</span>
            </template>
          </el-table-column>
          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <span :class="['task-badge', `task-badge--${row.status}`]">
                <el-icon v-if="row.status === 'running'" class="spin" style="margin-right:4px"><Loading /></el-icon>
                {{ taskStatusLabel(row.status) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column prop="startedAt" label="开始时间" width="170" />
          <el-table-column label="操作" width="150">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'running'"
                size="small"
                type="warning"
                @click="handleStop(row.runId)"
              >终止</el-button>
              <el-button
                size="small"
                text
                type="primary"
                @click="openReport(row.runId)"
              >报告</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- ── Steps edit dialog ─────────────────────────────────────── -->
    <el-dialog
      v-model="stepsPreviewVisible"
      title="编辑脚本步骤"
      width="min(92vw, 560px)"
      :show-close="true"
      @closed="editSteps = []; editScript = null"
    >
      <div class="preview-body">
        <el-icon v-if="stepsPreviewLoading" class="preview-loading"><Loading /></el-icon>
        <div v-else-if="editSteps.length === 0" class="empty-hint">暂无步骤(至少保留一步,否则无法保存)</div>
        <div v-else class="edit-list">
          <div v-for="(step, i) in editSteps" :key="step.id" class="edit-row">
            <div class="edit-row-header">
              <span class="timeline-seq">#{{ i + 1 }}</span>
              <span class="timeline-action">{{ mapActionType(step.type) }}</span>
              <el-button size="small" text type="danger" @click="removeEditStep(i)">删除</el-button>
            </div>
            <div class="edit-row-body">
              <!-- TAP_TEXT: 编辑 OCR 目标文本 -->
              <el-input
                v-if="step.type === 'TAP_TEXT'"
                v-model="step.textTarget" size="small" placeholder="OCR 目标文本"
              />
              <!-- TAP_IMAGE: 不可编辑 -->
              <span v-else-if="step.type === 'TAP_IMAGE'" class="edit-readonly">
                图片点击 ({{ pct(step.hintX) }}, {{ pct(step.hintY) }}) — 参数不可编辑
              </span>
              <!-- SWIPE / LONG_PRESS: 编辑时长 -->
              <div v-else-if="step.type === 'SWIPE' || step.type === 'LONG_PRESS'" class="edit-inline">
                <span class="edit-readonly">
                  <template v-if="step.type === 'SWIPE' && (step.x2 !== step.hintX || step.y2 !== step.hintY)">
                    滑动 ({{ pct(step.hintX) }},{{ pct(step.hintY) }}) → ({{ pct(step.x2) }},{{ pct(step.y2) }})
                  </template>
                  <template v-else>坐标 ({{ pct(step.hintX) }}, {{ pct(step.hintY) }})</template>
                </span>
                <el-input-number v-model="step.durationMs" :min="50" :max="10000" :step="50" size="small" />
                <span class="edit-unit">ms</span>
              </div>
              <!-- WAIT: 编辑等待秒数 -->
              <div v-else-if="step.type === 'WAIT'" class="edit-inline">
                <span class="edit-unit">等待</span>
                <el-input-number
                  :model-value="step.durationMs / 1000"
                  @update:model-value="(v: number | undefined) => step.durationMs = Math.round((v || 0) * 1000)"
                  :min="0.1" :max="60" :step="0.1" :precision="1" size="small"
                />
                <span class="edit-unit">秒</span>
              </div>
              <!-- KEY_EVENT: 下拉选 5 键 -->
              <el-select v-else-if="step.type === 'KEY_EVENT'" v-model="step.keyCode" size="small" placeholder="选择按键">
                <el-option v-for="k in KEY_OPTIONS" :key="k.code" :label="k.label" :value="k.code" />
              </el-select>
              <!-- INPUT_EVENT: 编辑输入文本 -->
              <el-input
                v-else-if="step.type === 'INPUT_EVENT'"
                v-model="step.inputText" size="small" placeholder="输入文本(仅英文/数字/符号)"
              />
              <!-- ASSERT: 断言文本标签增删 -->
              <div v-else-if="step.type === 'ASSERT'" class="edit-assert">
                <el-tag
                  v-for="(t, ti) in step.assertList" :key="ti"
                  closable size="small" @close="removeAssertText(step, ti)"
                  style="margin: 0 6px 6px 0"
                >{{ t }}</el-tag>
                <el-input
                  v-model="step.assertDraft" size="small" style="width: 160px"
                  placeholder="加断言文本回车" @keyup.enter="addAssertText(step)"
                />
              </div>
              <span v-else class="edit-readonly">{{ step.type }}</span>
            </div>
          </div>
        </div>
      </div>
      <template #footer>
        <el-button @click="stepsPreviewVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="savingSteps"
          :disabled="editSteps.length === 0"
          @click="handleSaveEdit"
        >保存</el-button>
      </template>
    </el-dialog>

    <!-- ── Report dialog ────────────────────────────────────────── -->
    <el-dialog
      v-model="reportVisible"
      title="回放报告"
      width="min(92vw, 820px)"
      :show-close="true"
      @closed="reportData = null"
    >
      <div v-if="reportLoading" style="text-align:center;padding:32px">
        <el-icon class="spin" style="font-size:32px;color:#a78bfa"><Loading /></el-icon>
      </div>
      <div v-else-if="reportData">
        <!-- Summary -->
        <div class="report-summary">
          <div class="report-stat">
            <div class="report-stat-label">脚本</div>
            <div class="report-stat-val">{{ reportData.run.scriptName }}</div>
          </div>
          <div class="report-stat">
            <div class="report-stat-label">设备</div>
            <div class="report-stat-val">{{ reportData.run.targetUdid }}</div>
          </div>
          <div class="report-stat">
            <div class="report-stat-label">状态</div>
            <div :class="['report-stat-val', `task-badge--${reportData.run.status}`]">
              {{ taskStatusLabel(reportData.run.status) }}
            </div>
          </div>
          <div class="report-stat">
            <div class="report-stat-label">通过/失败</div>
            <div class="report-stat-val">
              <span style="color:#4ade80">{{ reportData.run.passedRounds }}</span>
              /
              <span style="color:#f87171">{{ reportData.run.failedRounds }}</span>
            </div>
          </div>
        </div>

        <!-- Rounds accordion -->
        <el-collapse v-model="reportOpenRounds" style="margin-top:16px">
          <el-collapse-item
            v-for="round in reportData.rounds"
            :key="round.roundIdx"
            :name="round.roundIdx"
          >
            <template #title>
              <span :class="['round-badge', `round-badge--${round.status}`]" style="margin-right:8px">
                {{ roundStatusLabel(round.status) }}
              </span>
              <span style="color:#94a3b8;font-size:12px">
                第 {{ round.roundIdx + 1 }} 轮
                <span v-if="round.failReason" style="color:#f87171"> — {{ round.failReason }}</span>
              </span>
            </template>
            <!-- Step logs for this round -->
            <div class="step-log-list">
              <div
                v-for="log in logsForRound(round.roundIdx)"
                :key="log.id"
                :class="['step-log-row', log.status === 'error' ? 'step-log-row--error' : '']"
              >
                <span class="sl-type">{{ log.actionType }}</span>
                <span class="sl-params">{{ log.params }}</span>
                <span :class="['sl-status', log.status === 'ok' ? 'sl-ok' : 'sl-error']">
                  {{ log.status === 'ok' ? '✓' : '✗' }}
                </span>
                <span class="sl-dur">{{ log.durationMs }}ms</span>
                <div v-if="log.debugLog" class="sl-debug">{{ log.debugLog }}</div>
                <div v-if="log.failureImg" class="sl-failimg">
                  <div class="sl-failimg-label">失败现场截图</div>
                  <el-image
                    :src="`data:image/jpeg;base64,${log.failureImg}`"
                    :preview-src-list="[`data:image/jpeg;base64,${log.failureImg}`]"
                    :preview-teleported="true"
                    fit="contain"
                    class="sl-failimg-thumb"
                  />
                </div>
                <div v-if="log.diagCategory" class="sl-diag">
                  <span :class="['sl-diag-badge', `sl-diag-badge--${(log.diagBucket || 'UNKNOWN').toLowerCase()}`]">
                    {{ log.diagBucket }}
                  </span>
                  <span class="sl-diag-cat">{{ log.diagCategory }}</span>
                  <span class="sl-diag-conf">置信度 {{ ((log.diagConfidence || 0) * 100).toFixed(0) }}%</span>
                  <div v-if="log.diagExplanation" class="sl-diag-exp">依据:{{ log.diagExplanation }}</div>
                  <div v-if="log.diagSuggestion" class="sl-diag-sug">建议:{{ log.diagSuggestion }}</div>
                  <div class="sl-diag-label">
                    <span class="sl-diag-label-txt">人工纠正:</span>
                    <el-select
                      :model-value="log.diagLabel || undefined"
                      size="small"
                      placeholder="标注真实根因"
                      style="width: 180px"
                      @change="(val: string) => onLabel(log, val)"
                    >
                      <el-option v-for="c in DIAGNOSIS_CATEGORIES" :key="c" :label="c" :value="c" />
                    </el-select>
                  </div>
                </div>
              </div>
              <div v-if="logsForRound(round.roundIdx).length === 0" class="sl-empty">无步骤日志</div>
            </div>
          </el-collapse-item>
        </el-collapse>
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Loading, Refresh, Delete } from '@element-plus/icons-vue'
import {
  listScripts, deleteScript, startReplay, getScriptSteps, updateScript,
  listTasks, getTask, stopTask, getReport, deleteTask,
} from '../api/replay'
import { fetchDevices } from '../api/devices'
import { labelDiagnosis, DIAGNOSIS_CATEGORIES } from '../api/diagnosis'
import type { ReplayScript, Device, ScriptStep, ReplayRun, ReplayRound, ReplayStepLog, UpdateScriptRequest, ReplayStepType } from '../types'

// ── Tab ───────────────────────────────────────────────────────────────────────
const activeTab = ref<'scripts' | 'tasks'>('scripts')

// ── Scripts tab ───────────────────────────────────────────────────────────────
const scripts       = ref<ReplayScript[]>([])
const onlineDevices = ref<Device[]>([])
const loading       = ref(false)
const replayingId   = ref<number | null>(null)
const targetUdids   = ref<Record<number, string>>({})
const repeatCounts  = ref<Record<number, number>>({})

const scriptDateRange = ref<[string, string] | null>(null)
const selectedScripts = ref<ReplayScript[]>([])
const scriptTableRef  = ref<any>(null)

const filteredScripts = computed(() => inDateRange(scripts.value, s => s.createdAt, scriptDateRange.value))

function onScriptSelectionChange(rows: ReplayScript[]) { selectedScripts.value = rows }

async function handleBatchDeleteScripts() {
  const n = selectedScripts.value.length
  if (!n) return
  await ElMessageBox.confirm(`确定删除选中的 ${n} 个脚本？`, '批量删除', { type: 'warning' })
  await Promise.all(selectedScripts.value.map(s => deleteScript(s.id)))
  ElMessage.success(`已删除 ${n} 个脚本`)
  scriptTableRef.value?.clearSelection()
  selectedScripts.value = []
  await loadScripts()
}

const stepsPreviewVisible = ref(false)
const stepsPreviewLoading = ref(false)
const savingSteps         = ref(false)
const editScript          = ref<ReplayScript | null>(null)

interface EditStep {
  id: number
  type: ReplayStepType
  textTarget: string
  hintX: number
  hintY: number
  x2: number
  y2: number
  durationMs: number
  keyCode?: number
  inputText: string
  assertList: string[]
  assertDraft: string   // 当前正在输入的待添加断言文本
}
const editSteps = ref<EditStep[]>([])

const KEY_OPTIONS: { label: string; code: number }[] = [
  { label: '音量+', code: 24 }, { label: '音量-', code: 25 },
  { label: 'HOME', code: 3 }, { label: '返回', code: 4 }, { label: '菜单', code: 82 },
]

onMounted(() => {
  loadScripts()
  loadDevices()
  loadTasks()
  // Auto-refresh tasks every 5s while on the tasks tab (or always to keep badges fresh)
  taskTimer = setInterval(() => { loadTasks(true) }, 5000)
})

onUnmounted(() => { if (taskTimer) clearInterval(taskTimer) })

async function loadScripts() {
  loading.value = true
  try {
    scripts.value = await listScripts()
  } finally {
    loading.value = false
  }
}

async function loadDevices() {
  const devices = await fetchDevices()
  onlineDevices.value = devices.filter(d => d.status === 'online')
}

async function openStepsPreview(row: ReplayScript) {
  editScript.value = row
  stepsPreviewVisible.value = true
  stepsPreviewLoading.value = true
  editSteps.value = []
  try {
    const steps = await getScriptSteps(row.id)
    editSteps.value = steps.map(toEditStep)
  } catch {
    ElMessage.error('加载步骤失败')
    stepsPreviewVisible.value = false
  } finally {
    stepsPreviewLoading.value = false
  }
}

function toEditStep(s: ScriptStep): EditStep {
  let assertList: string[] = []
  if (s.assertTexts) {
    try { assertList = JSON.parse(s.assertTexts) } catch { assertList = [] }
  }
  return {
    id: s.id,
    type: s.type,
    textTarget: s.textTarget ?? '',
    hintX: s.hintX, hintY: s.hintY, x2: s.x2, y2: s.y2,
    durationMs: s.durationMs ?? 300,
    keyCode: s.keyCode,
    inputText: s.inputText ?? '',
    assertList,
    assertDraft: '',
  }
}

function removeEditStep(i: number) {
  editSteps.value.splice(i, 1)
}

function addAssertText(step: EditStep) {
  const t = step.assertDraft.trim()
  if (!t) return
  step.assertList.push(t)
  step.assertDraft = ''
}

function removeAssertText(step: EditStep, idx: number) {
  step.assertList.splice(idx, 1)
}

async function handleSaveEdit() {
  if (!editScript.value) return
  if (editSteps.value.length === 0) {
    ElMessage.warning('至少保留一步')
    return
  }
  const req: UpdateScriptRequest = {
    name: editScript.value.name,
    deviceUdid: editScript.value.deviceUdid,
    steps: editSteps.value.map(s => ({
      id: s.id,
      type: s.type,
      textTarget: s.type === 'TAP_TEXT' ? s.textTarget : undefined,
      hintX: s.hintX, hintY: s.hintY, x2: s.x2, y2: s.y2,
      durationMs: s.durationMs,
      keyCode: s.type === 'KEY_EVENT' ? s.keyCode : undefined,
      inputText: s.type === 'INPUT_EVENT' ? s.inputText : undefined,
      assertTexts: s.type === 'ASSERT' ? s.assertList : undefined,
    })),
  }
  savingSteps.value = true
  try {
    await updateScript(editScript.value.id, req)
    ElMessage.success('已保存')
    // 重新拉取以反映删除/重排后的结果
    const steps = await getScriptSteps(editScript.value.id)
    editSteps.value = steps.map(toEditStep)
  } catch {
    ElMessage.error('保存失败')
  } finally {
    savingSteps.value = false
  }
}

async function handleReplay(scriptId: number) {
  const udid   = targetUdids.value[scriptId]
  if (!udid) return
  const repeat = repeatCounts.value[scriptId] ?? 1
  replayingId.value = scriptId
  try {
    await startReplay(scriptId, udid, repeat)
    ElMessage.success(repeat > 1 ? `回放已启动（共 ${repeat} 次）` : '回放已启动，请查看设备')
    // Switch to tasks tab and refresh
    activeTab.value = 'tasks'
    await loadTasks()
  } catch (e) {
    ElMessage.error('回放启动失败')
  } finally {
    replayingId.value = null
  }
}

async function handleDelete(scriptId: number) {
  await ElMessageBox.confirm('确定删除此脚本？', '删除确认', { type: 'warning' })
  await deleteScript(scriptId)
  ElMessage.success('已删除')
  await loadScripts()
}

// ── Tasks tab ─────────────────────────────────────────────────────────────────
const tasks        = ref<ReplayRun[]>([])
const tasksLoading = ref(false)
const expandedRows = ref<string[]>([])
const roundsMap    = ref<Record<string, ReplayRound[]>>({})
let taskTimer: ReturnType<typeof setInterval> | null = null

const taskDateRange = ref<[string, string] | null>(null)
const selectedTasks = ref<ReplayRun[]>([])
const taskTableRef  = ref<any>(null)

const filteredTasks = computed(() => inDateRange(tasks.value, t => t.startedAt, taskDateRange.value))

function onTaskSelectionChange(rows: ReplayRun[]) { selectedTasks.value = rows }

async function handleBatchDeleteTasks() {
  const n = selectedTasks.value.length
  if (!n) return
  await ElMessageBox.confirm(`确定删除选中的 ${n} 条回放记录？`, '批量删除', { type: 'warning' })
  await Promise.all(selectedTasks.value.map(t => deleteTask(t.runId)))
  ElMessage.success(`已删除 ${n} 条记录`)
  taskTableRef.value?.clearSelection()
  selectedTasks.value = []
  await loadTasks()
}

/** Generic inclusive date-range filter on a "YYYY-MM-DD ..." field. */
function inDateRange<T>(rows: T[], pick: (r: T) => string | null | undefined, range: [string, string] | null): T[] {
  if (!range) return rows
  const [start, end] = range
  return rows.filter(r => {
    const d = (pick(r) || '').slice(0, 10)
    return d >= start && d <= end
  })
}

async function loadTasks(silent = false) {
  if (!silent) tasksLoading.value = true
  try {
    tasks.value = await listTasks()
    // Refresh rounds for already-expanded rows
    for (const runId of expandedRows.value) {
      await refreshRounds(runId, true)
    }
  } finally {
    if (!silent) tasksLoading.value = false
  }
}

async function onExpandChange(row: ReplayRun, currentExpandedRows: ReplayRun[]) {
  const isExpanded = currentExpandedRows.some(r => r.runId === row.runId)
  if (isExpanded) {
    if (!expandedRows.value.includes(row.runId)) expandedRows.value.push(row.runId)
    await refreshRounds(row.runId)
  } else {
    expandedRows.value = expandedRows.value.filter(id => id !== row.runId)
  }
}

async function refreshRounds(runId: string, silent = false) {
  if (!silent) roundsMap.value[runId] = undefined as any
  try {
    const data = await getTask(runId)
    roundsMap.value = { ...roundsMap.value, [runId]: data.rounds }
  } catch {
    roundsMap.value = { ...roundsMap.value, [runId]: [] }
  }
}

async function handleStop(runId: string) {
  await stopTask(runId)
  ElMessage.warning('终止指令已发送')
  await loadTasks()
}

// ── Report dialog ─────────────────────────────────────────────────────────────
const reportVisible   = ref(false)
const reportLoading   = ref(false)
const reportOpenRounds = ref<number[]>([])
const reportData      = ref<{ run: ReplayRun; rounds: ReplayRound[]; logs: ReplayStepLog[] } | null>(null)

async function openReport(runId: string) {
  reportVisible.value  = true
  reportLoading.value  = true
  reportData.value     = null
  reportOpenRounds.value = []
  try {
    reportData.value = await getReport(runId)
    // Auto-open all rounds
    reportOpenRounds.value = reportData.value.rounds.map(r => r.roundIdx)
  } catch {
    ElMessage.error('加载报告失败')
    reportVisible.value = false
  } finally {
    reportLoading.value = false
  }
}

function logsForRound(roundIdx: number): ReplayStepLog[] {
  if (!reportData.value) return []
  return reportData.value.logs.filter(l => l.roundIdx === roundIdx)
}

async function onLabel(log: ReplayStepLog, label: string) {
  try {
    await labelDiagnosis(log.id, label)
    log.diagLabel = label
    ElMessage.success('已标注')
  } catch (e) {
    ElMessage.error('标注失败')
  }
}

// ── Helpers ───────────────────────────────────────────────────────────────────
function taskStatusLabel(s: string) {
  return { running: '执行中', done: '完成', error: '失败', stopped: '已终止' }[s] ?? s
}

function roundStatusLabel(s: string) {
  return { running: '执行中', passed: '通过', failed: '失败' }[s] ?? s
}

function formatDuration(start: string | null, end: string | null): string {
  if (!start) return ''
  const ms = (end ? new Date(end) : new Date()).getTime() - new Date(start).getTime()
  if (ms < 1000) return `${ms}ms`
  return `${(ms / 1000).toFixed(1)}s`
}

function pct(v: number) { return `${(v * 100).toFixed(0)}%` }

function mapActionType(type: string): string {
  const map: Record<string, string> = {
    TAP_TEXT: 'Click', TAP_IMAGE: 'Click', SWIPE: 'Swipe',
    WAIT: 'Wait', KEY_EVENT: 'Key', INPUT_EVENT: 'Text',
    LONG_PRESS: 'LongPress', ASSERT: 'Assert',
  }
  return map[type] ?? type
}

</script>

<style scoped>
/* ── Spin animation ── */
.spin { animation: spin 1s linear infinite; }
@keyframes spin { from { transform: rotate(0deg); } to { transform: rotate(360deg); } }

/* ── Toolbar ── */
.toolbar {
  display: flex; align-items: center; gap: 12px;
  margin-bottom: 16px;
}
.toolbar-spacer { flex: 1; }
.sel-hint { color: #a78bfa; font-size: 12px; font-weight: 600; }

/* ── Pretty table ── */
.pretty-table {
  border-radius: 10px;
  overflow: hidden;
  border: 1px solid #1e293b;
  --el-table-border-color: #1e293b;
  --el-table-bg-color: transparent;
  --el-table-tr-bg-color: transparent;
  --el-table-header-bg-color: #0c1527;
  --el-table-header-text-color: #cbd5e1;
  --el-table-text-color: #cbd5e1;
  --el-table-row-hover-bg-color: #15213a;
  --el-fill-color-lighter: #0a1322;        /* stripe rows */
}
.pretty-table :deep(th.el-table__cell) {
  font-weight: 600;
  letter-spacing: .3px;
  border-bottom: 1px solid #1e293b;
}
.pretty-table :deep(td.el-table__cell) { border-bottom: 1px solid #15203a; }
.pretty-table :deep(.el-table__inner-wrapper::before) { background-color: #1e293b; }

/* ── Status badges ── */
.task-badge {
  display: inline-flex; align-items: center;
  padding: 2px 8px; border-radius: 10px; font-size: 11px; font-weight: 600;
}
.task-badge--running  { background: #1d4ed8; color: #bfdbfe; }
.task-badge--done     { background: #166534; color: #bbf7d0; }
.task-badge--error    { background: #991b1b; color: #fecaca; }
.task-badge--stopped  { background: #374151; color: #d1d5db; }

.round-badge {
  display: inline-flex; align-items: center;
  padding: 1px 7px; border-radius: 8px; font-size: 11px; font-weight: 600;
}
.round-badge--running { background: #1d4ed8; color: #bfdbfe; }
.round-badge--passed  { background: #166534; color: #bbf7d0; }
.round-badge--failed  { background: #991b1b; color: #fecaca; }

/* ── Rounds expand panel ── */
.rounds-panel { padding: 12px 24px; }
.rounds-loading { color: #64748b; font-size: 12px; display: flex; align-items: center; gap: 6px; }
.rounds-empty   { color: #475569; font-size: 12px; }
.rounds-list    { display: flex; flex-direction: column; gap: 6px; }
.round-row {
  display: flex; align-items: center; gap: 10px; font-size: 12px;
}
.round-idx  { color: #a78bfa; font-weight: 600; min-width: 50px; }
.round-fail { color: #f87171; flex: 1; }
.round-time { color: #64748b; margin-left: auto; }

/* ── Report dialog ── */
.report-summary {
  display: flex; gap: 24px; flex-wrap: wrap;
  padding: 12px 16px; background: #0c1527; border-radius: 8px;
  border: 1px solid #1e293b;
}
.report-stat-label { color: #64748b; font-size: 11px; margin-bottom: 2px; }
.report-stat-val   { color: #e2e8f0; font-size: 13px; font-weight: 600; }

/* ── Step log list in report ── */
.step-log-list { padding: 4px 0; }
.step-log-row {
  display: flex; align-items: baseline; gap: 8px;
  padding: 4px 8px; border-radius: 4px; font-size: 12px;
  flex-wrap: wrap;
}
.step-log-row--error { background: rgba(239,68,68,.08); }
.sl-type   { color: #a78bfa; font-weight: 600; min-width: 64px; }
.sl-params { color: #cbd5e1; flex: 1; }
.sl-status { font-weight: 700; min-width: 16px; }
.sl-ok     { color: #4ade80; }
.sl-error  { color: #f87171; }
.sl-dur    { color: #64748b; min-width: 48px; text-align: right; }
.sl-debug  {
  width: 100%; margin-top: 2px; padding: 6px 8px;
  background: #060e1e; border-radius: 4px;
  color: #94a3b8; font-size: 11px; white-space: pre-wrap; font-family: monospace;
}
.sl-empty  { color: #475569; font-size: 12px; padding: 8px; }
.sl-failimg { width: 100%; margin-top: 6px; }
.sl-failimg-label { color: #f87171; font-size: 11px; margin-bottom: 4px; }
.sl-failimg-thumb {
  max-width: 220px; border-radius: 6px; cursor: zoom-in;
  border: 1px solid rgba(248,113,113,.4);
}

/* ── Steps preview dialog ── */
.preview-body { max-height: 60vh; overflow-y: auto; padding: 4px 0; }
.empty-hint { color: #475569; font-size: 12px; padding: 16px 0; text-align: center; }
.timeline { }
.timeline-entry { display: flex; gap: 10px; align-items: flex-start; }
.timeline-left { display: flex; flex-direction: column; align-items: center; width: 14px; flex-shrink: 0; }
.timeline-dot { width: 10px; height: 10px; border-radius: 50%; background: #a78bfa; flex-shrink: 0; margin-top: 8px; }
.timeline-line { flex: 1; width: 2px; background: #1e293b; min-height: 16px; }
.timeline-card {
  flex: 1; background: #0c1527; border: 1px solid #1e293b;
  border-radius: 6px; padding: 8px 10px; margin-bottom: 10px;
  font-size: 12px; min-width: 0;
}
.timeline-card-header { display: flex; align-items: center; gap: 6px; margin-bottom: 4px; }
.timeline-seq    { color: #a78bfa; font-weight: 600; }
.timeline-action { font-weight: 600; color: #a78bfa; }
.timeline-params { color: #94a3b8; }

.preview-loading {
  display: block; margin: 32px auto; font-size: 32px; color: #a78bfa;
}

.edit-list { display: flex; flex-direction: column; gap: 12px; }
.edit-row { border: 1px solid #2a2a3a; border-radius: 8px; padding: 10px 12px; }
.edit-row-header { display: flex; align-items: center; gap: 10px; margin-bottom: 8px; }
.edit-row-body { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.edit-inline { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.edit-unit { color: #94a3b8; font-size: 12px; }
.edit-readonly { color: #94a3b8; font-size: 13px; }
.edit-assert { display: flex; align-items: center; flex-wrap: wrap; }
.sl-diag {
  grid-column: 1 / -1;
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 6px;
  background: #f7f8fa;
  font-size: 12px;
  line-height: 1.6;
}
.sl-diag-badge {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 10px;
  color: #fff;
  font-weight: 600;
  margin-right: 8px;
}
.sl-diag-badge--env { background: #e6a23c; }
.sl-diag-badge--real { background: #f56c6c; }
.sl-diag-badge--unknown { background: #909399; }
.sl-diag-cat { font-weight: 600; margin-right: 8px; }
.sl-diag-conf { color: #909399; }
.sl-diag-exp, .sl-diag-sug { color: #606266; margin-top: 2px; }
.sl-diag-label { margin-top: 6px; display: flex; align-items: center; gap: 6px; }
.sl-diag-label-txt { color: #909399; }
</style>

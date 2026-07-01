<template>
  <div>
    <div class="toolbar">
      <h2 class="title">批次详情</h2>
      <div>
        <el-tag v-if="detail" :type="statusType(detail.suiteRun.status)">
          {{ statusLabel(detail.suiteRun.status) }}
        </el-tag>
        <el-button style="margin-left: 12px" @click="$router.push('/suite-runs')">返回</el-button>
      </div>
    </div>

    <div v-if="detail" class="meta">
      测试集:<strong>{{ detail.suiteRun.suiteName }}</strong> ·
      设备 {{ detail.suiteRun.totalDevices }} 台 ·
      开始 {{ detail.suiteRun.startedAt }}
    </div>

    <div class="device-grid" v-if="detail">
      <div v-for="dev in detail.devices" :key="dev.deviceRun.targetUdid" class="device-card">
        <div class="card-head">
          <span class="udid">{{ dev.deviceRun.targetUdid }}</span>
          <el-tag size="small" :type="devStatusType(dev.deviceRun.status)">
            {{ devStatusLabel(dev.deviceRun.status) }}
          </el-tag>
        </div>
        <div class="progress">
          第 {{ dev.deviceRun.passedScripts + dev.deviceRun.failedScripts }}/{{ dev.scriptRuns.length || '?' }} 脚本 ·
          通过 {{ dev.deviceRun.passedScripts }} · 失败 {{ dev.deviceRun.failedScripts }}
        </div>
        <div v-if="dev.deviceRun.failReason" class="fail-reason">{{ dev.deviceRun.failReason }}</div>
        <div class="script-list">
          <div v-for="run in dev.scriptRuns" :key="run.runId" class="script-row">
            <el-tag size="small" :type="run.status === 'done' ? 'success' : run.status === 'error' ? 'danger' : 'info'">
              {{ runStatusLabel(run.status) }}
            </el-tag>
            <span class="script-name">{{ run.scriptName }}</span>
            <el-button size="small" text type="primary" @click="openReport(run.runId)">报告</el-button>
          </div>
        </div>
      </div>
    </div>

    <!-- 单脚本报告下钻弹窗(复用现有 getReport) -->
    <el-dialog v-model="reportVisible" title="回放报告" width="720px">
      <div v-if="report">
        <div class="report-head">
          {{ report.run.scriptName }} · 状态 {{ report.run.status }} ·
          通过轮 {{ report.run.passedRounds }} / 失败轮 {{ report.run.failedRounds }}
        </div>
        <el-table :data="report.logs" size="small" max-height="420">
          <el-table-column prop="stepIdx" label="#" width="50" />
          <el-table-column prop="actionType" label="动作" width="90" />
          <el-table-column prop="params" label="参数" />
          <el-table-column label="结果" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'ok' ? 'success' : 'danger'">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="durationMs" label="耗时(ms)" width="100" />
        </el-table>
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, watch, onUnmounted } from 'vue'
import { useRoute } from 'vue-router'
import * as suiteApi from '../api/suites'
import { getReport } from '../api/replay'
import type { SuiteRunDetail, ReplayRun, ReplayRound, ReplayStepLog } from '../types'

const route = useRoute()

const detail = ref<SuiteRunDetail | null>(null)
const reportVisible = ref(false)
const report = ref<{ run: ReplayRun; rounds: ReplayRound[]; logs: ReplayStepLog[] } | null>(null)
let timer: number | undefined

function statusType(s: string): 'success' | 'danger' | 'warning' | 'info' {
  if (s === 'done') return 'success'
  if (s === 'failed') return 'danger'
  if (s === 'stopped') return 'warning'
  return 'info'
}
function statusLabel(s: string): string {
  return { running: '进行中', done: '完成', failed: '失败', stopped: '已停止' }[s] ?? s
}
function devStatusType(s: string): 'success' | 'danger' | 'warning' | 'info' {
  return { passed: 'success', failed: 'danger', stopped: 'warning', running: 'info' }[s] as any ?? 'info'
}
function devStatusLabel(s: string): string {
  return { running: '运行中', passed: '通过', failed: '失败', stopped: '已停止' }[s] ?? s
}
function runStatusLabel(s: string): string {
  return { running: '进行中', done: '通过', error: '失败', stopped: '停止' }[s] ?? s
}

async function refresh(): Promise<SuiteRunDetail> {
  const id = route.params.suiteRunId as string
  const d = await suiteApi.getSuiteRun(id)
  detail.value = d
  // 批次结束则停止轮询
  if (d.suiteRun.status !== 'running' && timer) {
    clearInterval(timer)
    timer = undefined
  }
  return d
}

async function openReport(runId: string) {
  report.value = await getReport(runId)
  reportVisible.value = true
}

// suiteRunId 变化时(同一路由组件被复用、仅参数变化)重新拉取并重启轮询,
// 否则会继续显示上一次批次的数据。immediate 覆盖首次进入。
watch(() => route.params.suiteRunId, async () => {
  if (timer) { clearInterval(timer); timer = undefined }
  detail.value = null
  const d = await refresh()
  if (d.suiteRun.status === 'running') {
    timer = window.setInterval(refresh, 2000)
  }
}, { immediate: true })

onUnmounted(() => { if (timer) clearInterval(timer) })
</script>

<style scoped>
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; }
.title { color: #e2e8f0; font-size: 18px; margin: 0; }
.meta { color: #94a3b8; font-size: 13px; margin-bottom: 16px; }
.device-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 12px; }
.device-card { background: #0f172a; border: 1px solid #1e40af; border-radius: 8px; padding: 14px; }
.card-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; }
.udid { color: #e2e8f0; font-size: 13px; font-weight: 600; }
.progress { color: #94a3b8; font-size: 12px; margin-bottom: 6px; }
.fail-reason { color: #ef4444; font-size: 12px; margin-bottom: 6px; }
.script-list { margin-top: 6px; }
.script-row { display: flex; align-items: center; gap: 8px; padding: 3px 0; }
.script-name { flex: 1; color: #cbd5e1; font-size: 12px; }
.report-head { color: #94a3b8; font-size: 13px; margin-bottom: 10px; }
</style>

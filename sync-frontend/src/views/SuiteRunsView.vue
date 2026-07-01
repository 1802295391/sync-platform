<template>
  <div>
    <div class="toolbar">
      <h2 class="title">批次记录</h2>
      <el-button @click="refresh">刷新</el-button>
    </div>

    <div class="stats-bar">
      <div class="stat-card">
        <span class="stat-val">{{ runs.length }}</span>
        <span class="stat-label">总批次</span>
      </div>
      <div class="stat-card accent-blue">
        <span class="stat-val">{{ statusCount('running') }}</span>
        <span class="stat-label">进行中</span>
      </div>
      <div class="stat-card accent-green">
        <span class="stat-val">{{ statusCount('done') }}</span>
        <span class="stat-label">完成</span>
      </div>
      <div class="stat-card accent-red">
        <span class="stat-val">{{ statusCount('failed') }}</span>
        <span class="stat-label">失败</span>
      </div>
    </div>

    <el-empty v-if="!loading && runs.length === 0" description="还没有运行记录" />

    <el-table v-else :data="runs" v-loading="loading" style="width: 100%">
      <el-table-column prop="suiteName" label="测试集" />
      <el-table-column prop="totalDevices" label="设备数" width="100" />
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="startedAt" label="开始时间" width="200" />
      <el-table-column label="操作" width="240">
        <template #default="{ row }">
          <el-button size="small" type="primary" @click="goDetail(row)">详情</el-button>
          <el-button size="small" v-if="row.status === 'running'" type="warning" @click="onStop(row)">停止</el-button>
          <el-button size="small" type="danger" :disabled="row.status === 'running'" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as suiteApi from '../api/suites'
import type { SuiteRun } from '../types'

const router = useRouter()
const runs = ref<SuiteRun[]>([])
const loading = ref(false)

function statusType(s: string): 'success' | 'danger' | 'warning' | 'info' {
  if (s === 'done') return 'success'
  if (s === 'failed') return 'danger'
  if (s === 'stopped') return 'warning'
  if (s === 'running') return 'info'
  return 'info'
}
function statusLabel(s: string): string {
  return { running: '进行中', done: '完成', failed: '失败', stopped: '已停止' }[s] ?? s
}

function statusCount(s: string): number {
  return runs.value.filter(r => r.status === s).length
}

async function refresh() {
  loading.value = true
  try {
    runs.value = await suiteApi.listSuiteRuns()
  } finally {
    loading.value = false
  }
}

function goDetail(row: SuiteRun) {
  router.push(`/suite-runs/${row.suiteRunId}`)
}

async function onStop(row: SuiteRun) {
  await suiteApi.stopSuiteRun(row.suiteRunId)
  ElMessage.success('停止指令已发送')
  refresh()
}

async function onDelete(row: SuiteRun) {
  await ElMessageBox.confirm('确认删除该批次记录(含子回放)?', '提示', { type: 'warning' })
  await suiteApi.deleteSuiteRun(row.suiteRunId)
  ElMessage.success('已删除')
  refresh()
}

onMounted(refresh)
</script>

<style scoped>
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.title { color: #e2e8f0; font-size: 18px; margin: 0; }
.stats-bar { display: flex; gap: 12px; margin-bottom: 20px; }
.stat-card {
  flex: 1; background: rgba(30, 41, 59, 0.6);
  border: 1px solid rgba(148, 163, 184, 0.15); border-radius: 10px;
  padding: 14px 16px; text-align: center;
}
.stat-val { display: block; font-size: 24px; font-weight: 500; color: #e2e8f0; }
.stat-label { display: block; font-size: 12px; color: #64748b; margin-top: 4px; }
.stat-card.accent-green .stat-val { color: #4ade80; }
.stat-card.accent-blue .stat-val { color: #60a5fa; }
.stat-card.accent-red .stat-val { color: #f87171; }
</style>

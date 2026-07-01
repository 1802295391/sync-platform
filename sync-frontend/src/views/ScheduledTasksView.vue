<template>
  <div>
    <div class="toolbar">
      <h2 class="title">定时任务</h2>
      <div>
        <el-button @click="refresh">刷新</el-button>
        <el-button type="primary" @click="openCreate">新建</el-button>
      </div>
    </div>

    <div class="stats-bar">
      <div class="stat-card">
        <span class="stat-val">{{ tasks.length }}</span>
        <span class="stat-label">总任务</span>
      </div>
      <div class="stat-card accent-green">
        <span class="stat-val">{{ enabledCount }}</span>
        <span class="stat-label">已启用</span>
      </div>
      <div class="stat-card">
        <span class="stat-val">{{ totalDevices }}</span>
        <span class="stat-label">关联设备</span>
      </div>
      <div class="stat-card accent-blue">
        <span class="stat-val">{{ nextFireCount }}</span>
        <span class="stat-label">有待触发</span>
      </div>
    </div>

    <el-empty v-if="!loading && tasks.length === 0" description="还没有定时任务">
      <el-button type="primary" @click="openCreate">新建任务</el-button>
    </el-empty>

    <el-table v-else :data="tasks" v-loading="loading" style="width: 100%">
      <el-table-column prop="name" label="名称" />
      <el-table-column label="目标" width="220">
        <template #default="{ row }">{{ targetLabel(row) }}</template>
      </el-table-column>
      <el-table-column prop="cron" label="cron" width="140" />
      <el-table-column label="设备数" width="90">
        <template #default="{ row }">{{ udidCount(row.targetUdids) }}</template>
      </el-table-column>
      <el-table-column label="启用" width="90">
        <template #default="{ row }">
          <el-switch :model-value="row.enabled" @change="(v: boolean) => onToggle(row, v)" />
        </template>
      </el-table-column>
      <el-table-column prop="nextFireAt" label="下次触发" width="200" />
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="createVisible" title="新建定时任务" width="560px">
      <el-form label-width="90px">
        <el-form-item label="名称">
          <el-input v-model="form.name" placeholder="如:夜间登录回归" />
        </el-form-item>
        <el-form-item label="目标类型">
          <el-radio-group v-model="form.targetType" @change="form.targetId = undefined">
            <el-radio label="suite">测试集</el-radio>
            <el-radio label="script">单脚本</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="目标">
          <el-select v-model="form.targetId" placeholder="请选择" style="width: 100%">
            <el-option
              v-for="opt in targetOptions"
              :key="opt.id"
              :label="opt.name"
              :value="opt.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="cron">
          <el-input v-model="form.cron" placeholder="0 2 * * *" />
          <div class="hint">5 段标准 cron。例:每天 02:00 = <code>0 2 * * *</code>;每周一 09:30 = <code>30 9 * * 1</code></div>
        </el-form-item>
        <el-form-item label="设备">
          <el-select v-model="form.targetUdids" multiple placeholder="选择设备(在线)" style="width: 100%">
            <el-option
              v-for="d in devices"
              :key="d.udid"
              :label="`${d.model || d.udid} (${d.status})`"
              :value="d.udid"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" @click="onCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as schedApi from '../api/scheduled'
import { listSuites } from '../api/suites'
import { listScripts } from '../api/replay'
import { fetchDevices } from '../api/devices'
import type { ScheduledTask, Device } from '../types'

const tasks = ref<ScheduledTask[]>([])
const loading = ref(false)
const devices = ref<Device[]>([])
const suiteOptions = ref<{ id: number; name: string }[]>([])
const scriptOptions = ref<{ id: number; name: string }[]>([])

const createVisible = ref(false)
const form = ref<{
  name: string
  targetType: 'suite' | 'script'
  targetId: number | undefined
  cron: string
  targetUdids: string[]
}>({ name: '', targetType: 'suite', targetId: undefined, cron: '0 2 * * *', targetUdids: [] })

const targetOptions = computed(() =>
  form.value.targetType === 'suite' ? suiteOptions.value : scriptOptions.value,
)

function udidCount(s: string): number {
  return s ? s.split(',').filter(Boolean).length : 0
}
const enabledCount = computed(() => tasks.value.filter(t => t.enabled).length)
const totalDevices = computed(() => {
  const ids = new Set<string>()
  tasks.value.forEach(t => t.targetUdids?.split(',').filter(Boolean).forEach(u => ids.add(u)))
  return ids.size
})
const nextFireCount = computed(() => tasks.value.filter(t => t.enabled && t.nextFireAt).length)
function targetLabel(row: ScheduledTask): string {
  const pool = row.targetType === 'suite' ? suiteOptions.value : scriptOptions.value
  const hit = pool.find(o => o.id === row.targetId)
  const typeName = row.targetType === 'suite' ? '测试集' : '脚本'
  return `${typeName} · ${hit ? hit.name : '#' + row.targetId}`
}

async function refresh() {
  loading.value = true
  try {
    tasks.value = await schedApi.listScheduledTasks()
  } finally {
    loading.value = false
  }
}

async function loadOptions() {
  const [suites, scripts, devs] = await Promise.all([listSuites(), listScripts(), fetchDevices()])
  suiteOptions.value = suites.map(s => ({ id: s.id, name: s.name }))
  scriptOptions.value = scripts.map(s => ({ id: s.id, name: s.name }))
  devices.value = devs
}

function openCreate() {
  form.value = { name: '', targetType: 'suite', targetId: undefined, cron: '0 2 * * *', targetUdids: [] }
  createVisible.value = true
}

async function onCreate() {
  if (!form.value.name || form.value.targetId == null || form.value.targetUdids.length === 0) {
    ElMessage.warning('请填写名称、目标和至少一台设备')
    return
  }
  try {
    await schedApi.createScheduledTask({
      name: form.value.name,
      targetType: form.value.targetType,
      targetId: form.value.targetId,
      cron: form.value.cron,
      targetUdids: form.value.targetUdids,
    })
    ElMessage.success('已创建')
    createVisible.value = false
    refresh()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.error ?? '创建失败')
  }
}

async function onToggle(row: ScheduledTask, enabled: boolean) {
  const updated = await schedApi.setScheduledTaskEnabled(row.id, enabled)
  row.enabled = updated.enabled
  row.nextFireAt = updated.nextFireAt
}

async function onDelete(row: ScheduledTask) {
  await ElMessageBox.confirm(`确认删除定时任务「${row.name}」?`, '提示', { type: 'warning' })
  await schedApi.deleteScheduledTask(row.id)
  ElMessage.success('已删除')
  refresh()
}

onMounted(async () => {
  await loadOptions()
  await refresh()
})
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
.hint { color: #94a3b8; font-size: 12px; margin-top: 4px; }
.hint code { color: #a78bfa; }
</style>

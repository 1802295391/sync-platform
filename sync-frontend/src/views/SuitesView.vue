<template>
  <div>
    <div class="toolbar">
      <h2 class="title">测试集</h2>
      <el-button type="primary" @click="openCreate">新建测试集</el-button>
    </div>

    <div class="stats-bar">
      <div class="stat-card">
        <span class="stat-val">{{ suites.length }}</span>
        <span class="stat-label">总测试集</span>
      </div>
      <div class="stat-card">
        <span class="stat-val">{{ totalScripts }}</span>
        <span class="stat-label">总脚本数</span>
      </div>
      <div class="stat-card accent-blue">
        <span class="stat-val">{{ allScripts.length }}</span>
        <span class="stat-label">可用脚本</span>
      </div>
      <div class="stat-card accent-green">
        <span class="stat-val">{{ onlineDevices.length }}</span>
        <span class="stat-label">在线设备</span>
      </div>
    </div>

    <el-empty v-if="!loading && suites.length === 0" description="还没有测试集">
      <el-button type="primary" @click="openCreate">新建测试集</el-button>
    </el-empty>

    <el-table v-else :data="suites" v-loading="loading" style="width: 100%">
      <el-table-column prop="name" label="名称" />
      <el-table-column prop="scriptCount" label="脚本数" width="100" />
      <el-table-column prop="createdAt" label="创建时间" width="200" />
      <el-table-column label="操作" width="260">
        <template #default="{ row }">
          <el-button size="small" type="success" @click="openRun(row)">运行</el-button>
          <el-button size="small" @click="openEdit(row)">编辑</el-button>
          <el-button size="small" type="danger" @click="onDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 新建/编辑弹窗 -->
    <el-dialog v-model="editVisible" :title="editId ? '编辑测试集' : '新建测试集'" width="640px">
      <el-form label-width="80px">
        <el-form-item label="名称">
          <el-input v-model="editName" placeholder="测试集名称" />
        </el-form-item>
        <el-form-item label="脚本">
          <div class="script-picker">
            <div class="avail">
              <div class="picker-label">可选脚本</div>
              <el-checkbox-group v-model="pickedIds">
                <div v-for="s in allScripts" :key="s.id" class="pick-row">
                  <el-checkbox :value="s.id">{{ s.name }}</el-checkbox>
                </div>
              </el-checkbox-group>
            </div>
            <div class="ordered">
              <div class="picker-label">执行顺序(选中项)</div>
              <div v-for="(sid, idx) in orderedIds" :key="sid" class="ord-row">
                <span class="ord-idx">{{ idx + 1 }}</span>
                <span class="ord-name">{{ scriptName(sid) }}</span>
                <el-button size="small" text :disabled="idx === 0" @click="moveUp(idx)">↑</el-button>
                <el-button size="small" text :disabled="idx === orderedIds.length - 1" @click="moveDown(idx)">↓</el-button>
              </div>
              <div v-if="orderedIds.length === 0" class="empty-hint">未选择脚本</div>
            </div>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!canSave" @click="onSave">保存</el-button>
      </template>
    </el-dialog>

    <!-- 运行弹窗 -->
    <el-dialog v-model="runVisible" title="运行测试集" width="560px">
      <div class="run-hint">选择要并行回放的在线设备:</div>
      <el-checkbox-group v-model="runUdids">
        <div v-for="d in onlineDevices" :key="d.udid" class="dev-row">
          <el-checkbox :value="d.udid">{{ d.brand }} {{ d.model }} · {{ d.udid }}</el-checkbox>
        </div>
      </el-checkbox-group>
      <div v-if="onlineDevices.length === 0" class="empty-hint">暂无在线设备</div>
      <template #footer>
        <el-button @click="runVisible = false">取消</el-button>
        <el-button type="success" :disabled="runUdids.length === 0" @click="onRun">开始回放</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as suiteApi from '../api/suites'
import { listScripts } from '../api/replay'
import { useDeviceStore } from '../stores/useDeviceStore'
import type { SuiteSummary, ReplayScript } from '../types'

const router = useRouter()
const deviceStore = useDeviceStore()

const suites = ref<SuiteSummary[]>([])
const allScripts = ref<ReplayScript[]>([])
const loading = ref(false)

const editVisible = ref(false)
const editId = ref<number | null>(null)
const editName = ref('')
const pickedIds = ref<number[]>([])      // 复选框选中集合(无序)
const orderedIds = ref<number[]>([])     // 维护顺序的列表

const runVisible = ref(false)
const runSuiteId = ref<number | null>(null)
const runUdids = ref<string[]>([])

const onlineDevices = computed(() => deviceStore.devices.filter(d => d.status === 'online'))
const canSave = computed(() => editName.value.trim().length > 0 && orderedIds.value.length > 0)
const totalScripts = computed(() => suites.value.reduce((n, s) => n + s.scriptCount, 0))

function scriptName(id: number): string {
  return allScripts.value.find(s => s.id === id)?.name ?? `#${id}`
}

// pickedIds 变化时同步 orderedIds:新增追加末尾,移除则剔除,保留既有顺序
function syncOrder() {
  const set = new Set(pickedIds.value)
  orderedIds.value = orderedIds.value.filter(id => set.has(id))
  for (const id of pickedIds.value) {
    if (!orderedIds.value.includes(id)) orderedIds.value.push(id)
  }
}

function moveUp(idx: number) {
  if (idx <= 0) return
  const arr = orderedIds.value
  ;[arr[idx - 1], arr[idx]] = [arr[idx], arr[idx - 1]]
}
function moveDown(idx: number) {
  const arr = orderedIds.value
  if (idx >= arr.length - 1) return
  ;[arr[idx + 1], arr[idx]] = [arr[idx], arr[idx + 1]]
}

async function refresh() {
  loading.value = true
  try {
    suites.value = await suiteApi.listSuites()
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editId.value = null
  editName.value = ''
  pickedIds.value = []
  orderedIds.value = []
  editVisible.value = true
}

async function openEdit(row: SuiteSummary) {
  const detail = await suiteApi.getSuite(row.id)
  editId.value = row.id
  editName.value = detail.name
  orderedIds.value = [...detail.scriptIds]
  pickedIds.value = [...detail.scriptIds]
  editVisible.value = true
}

async function onSave() {
  syncOrder()
  if (editId.value) {
    await suiteApi.updateSuite(editId.value, editName.value.trim(), orderedIds.value)
    ElMessage.success('已更新')
  } else {
    await suiteApi.createSuite(editName.value.trim(), orderedIds.value)
    ElMessage.success('已创建')
  }
  editVisible.value = false
  refresh()
}

async function onDelete(row: SuiteSummary) {
  await ElMessageBox.confirm(`确认删除测试集「${row.name}」?`, '提示', { type: 'warning' })
  await suiteApi.deleteSuite(row.id)
  ElMessage.success('已删除')
  refresh()
}

function openRun(row: SuiteSummary) {
  runSuiteId.value = row.id
  runUdids.value = []
  runVisible.value = true
}

async function onRun() {
  if (!runSuiteId.value) return
  const { suiteRunId } = await suiteApi.runSuite(runSuiteId.value, runUdids.value)
  runVisible.value = false
  router.push(`/suite-runs/${suiteRunId}`)
}

watch(pickedIds, syncOrder)

onMounted(async () => {
  await deviceStore.fetchAll()
  allScripts.value = await listScripts()
  refresh()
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
.script-picker { display: flex; gap: 16px; width: 100%; }
.avail, .ordered { flex: 1; border: 1px solid #1e40af; border-radius: 6px; padding: 10px; max-height: 280px; overflow-y: auto; }
.picker-label { color: #94a3b8; font-size: 12px; margin-bottom: 8px; }
.pick-row, .ord-row { display: flex; align-items: center; gap: 6px; padding: 2px 0; }
.ord-idx { color: #a78bfa; width: 18px; }
.ord-name { flex: 1; color: #e2e8f0; font-size: 13px; }
.dev-row { padding: 4px 0; }
.run-hint { color: #94a3b8; margin-bottom: 10px; }
.empty-hint { color: #64748b; font-size: 13px; padding: 8px 0; }
</style>

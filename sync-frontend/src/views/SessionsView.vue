<template>
  <div>
    <div class="toolbar">
      <span class="page-title">同步会话</span>
      <el-button type="primary" style="margin-left: auto;" @click="openDialog">+ 新建会话</el-button>
    </div>

    <el-alert v-if="sessionStore.error" :title="sessionStore.error" type="error" style="margin-bottom: 16px;" />

    <div class="stats-bar">
      <div class="stat-card">
        <span class="stat-val">{{ sessionStore.sessions.length }}</span>
        <span class="stat-label">总会话</span>
      </div>
      <div class="stat-card accent-green">
        <span class="stat-val">{{ activeCount }}</span>
        <span class="stat-label">运行中</span>
      </div>
      <div class="stat-card">
        <span class="stat-val">{{ totalSlaves }}</span>
        <span class="stat-label">从设备</span>
      </div>
      <div class="stat-card accent-blue">
        <span class="stat-val">{{ onlineDeviceCount }}</span>
        <span class="stat-label">在线设备</span>
      </div>
    </div>

    <el-empty v-if="!sessionStore.loading && sessionStore.sessions.length === 0" description="还没有同步会话">
      <el-button type="primary" @click="openDialog">新建会话</el-button>
    </el-empty>

    <el-table v-else :data="sessionStore.sessions" v-loading="sessionStore.loading" style="width: 100%;">
      <el-table-column prop="name" label="会话名" />
      <el-table-column label="主控设备">
        <template #default="{ row }">{{ deviceName(row.masterDeviceId) }}</template>
      </el-table-column>
      <el-table-column label="从设备">
        <template #default="{ row }">
          {{ row.slaveDeviceIds.slice(0, 2).map(deviceName).join(', ') }}
          <span v-if="row.slaveDeviceIds.length > 2" style="color: #64748b;">
            +{{ row.slaveDeviceIds.length - 2 }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.status === 'active' ? 'success' : 'info'">
            {{ row.status === 'active' ? '运行中' : '已关闭' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="160">
        <template #default="{ row }">
          <template v-if="row.status === 'active'">
            <el-button size="small" type="primary" @click="enterConsole(row.id)">进入</el-button>
            <el-button size="small" type="danger" @click="handleClose(row.id)">关闭</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>

    <!-- 创建会话 Dialog -->
    <el-dialog v-model="dialogVisible" title="新建会话" width="480px">
      <el-form :model="form" label-width="80px">
        <el-form-item label="会话名称">
          <el-input v-model="form.name" placeholder="请输入会话名称" />
        </el-form-item>
        <el-form-item label="主控设备">
          <el-select v-model="form.masterDeviceId" placeholder="选择主控设备" style="width: 100%;">
            <el-option
              v-for="d in onlineDevices"
              :key="d.id"
              :label="`${d.brand} ${d.model}`"
              :value="d.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="从设备">
          <el-select
            v-model="form.slaveDeviceIds"
            multiple
            placeholder="选择从设备（可多选）"
            style="width: 100%;"
          >
            <el-option
              v-for="d in slaveOptions"
              :key="d.id"
              :label="`${d.brand} ${d.model}`"
              :value="d.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="创建人">
          <el-input v-model="form.createdBy" placeholder="请输入创建人" />
        </el-form-item>
      </el-form>
      <el-alert v-if="createError" :title="createError" type="error" style="margin-top: 8px;" />
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="handleCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useDeviceStore } from '../stores/useDeviceStore'
import { useSessionStore } from '../stores/useSessionStore'

const router = useRouter()
const deviceStore = useDeviceStore()
const sessionStore = useSessionStore()

const dialogVisible = ref(false)
const creating = ref(false)
const createError = ref<string | null>(null)

const form = reactive({
  name: '',
  masterDeviceId: null as number | null,
  slaveDeviceIds: [] as number[],
  createdBy: ''
})

onMounted(async () => {
  await Promise.all([deviceStore.fetchAll(), sessionStore.fetchAll()])
  // 读取设备管理页预填的设备 ID
  const prefill = sessionStorage.getItem('prefillDeviceIds')
  if (prefill) {
    const ids: number[] = JSON.parse(prefill)
    sessionStorage.removeItem('prefillDeviceIds')
    if (ids.length >= 2) {
      form.masterDeviceId = ids[0]
      form.slaveDeviceIds = ids.slice(1)
      dialogVisible.value = true
    }
  }
})

const onlineDevices = computed(() => deviceStore.devices.filter(d => d.status === 'online'))
const slaveOptions = computed(() => onlineDevices.value.filter(d => d.id !== form.masterDeviceId))
const activeCount = computed(() => sessionStore.sessions.filter(s => s.status === 'active').length)
const totalSlaves = computed(() => sessionStore.sessions.reduce((n, s) => n + s.slaveDeviceIds.length, 0))
const onlineDeviceCount = computed(() => onlineDevices.value.length)

function deviceName(id: number): string {
  const d = deviceStore.devices.find(d => d.id === id)
  return d ? `${d.brand} ${d.model}` : `#${id}`
}

function openDialog() {
  form.name = ''
  form.masterDeviceId = null
  form.slaveDeviceIds = []
  form.createdBy = ''
  createError.value = null
  dialogVisible.value = true
}

async function handleCreate() {
  if (!form.name || !form.masterDeviceId || !form.slaveDeviceIds.length || !form.createdBy) {
    createError.value = '请填写所有必填字段'
    return
  }
  creating.value = true
  createError.value = null
  try {
    const session = await sessionStore.create({
      name: form.name,
      masterDeviceId: form.masterDeviceId,
      slaveDeviceIds: form.slaveDeviceIds,
      createdBy: form.createdBy
    })
    dialogVisible.value = false
    router.push(`/console/${session.id}`)
  } catch {
    createError.value = '创建会话失败，请重试'
  } finally {
    creating.value = false
  }
}

async function handleClose(id: number) {
  await sessionStore.close(id)
}

function enterConsole(id: number) {
  router.push(`/console/${id}`)
}
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  margin-bottom: 20px;
}
.page-title {
  color: #e2e8f0;
  font-size: 16px;
  font-weight: 600;
}
.stats-bar {
  display: flex;
  gap: 12px;
  margin-bottom: 20px;
}
.stat-card {
  flex: 1;
  background: rgba(30, 41, 59, 0.6);
  border: 1px solid rgba(148, 163, 184, 0.15);
  border-radius: 10px;
  padding: 14px 16px;
  text-align: center;
}
.stat-val {
  display: block;
  font-size: 24px;
  font-weight: 500;
  color: #e2e8f0;
}
.stat-label {
  display: block;
  font-size: 12px;
  color: #64748b;
  margin-top: 4px;
}
.stat-card.accent-green .stat-val { color: #4ade80; }
.stat-card.accent-blue .stat-val { color: #60a5fa; }
</style>

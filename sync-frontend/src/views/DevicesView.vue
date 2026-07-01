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

<template>
  <el-dialog v-model="visible" title="添加从设备" width="480px">
    <div v-if="availableDevices.length === 0" style="color:#64748b;text-align:center;padding:16px;">
      没有可用的在线设备
    </div>
    <el-checkbox-group v-else v-model="selectedIds">
      <div v-for="d in availableDevices" :key="d.id" class="device-row">
        <el-checkbox :value="d.id">
          {{ d.brand }} {{ d.model }}
          <span class="udid">{{ d.udid }}</span>
        </el-checkbox>
      </div>
    </el-checkbox-group>
    <template #footer>
      <el-button @click="cancel">取消</el-button>
      <el-button
        type="primary"
        :disabled="selectedIds.length === 0"
        :loading="loading"
        @click="confirm"
      >
        确认添加
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { useDeviceStore } from '../stores/useDeviceStore'
import { addSessionSlaves } from '../api/sessions'

const props = defineProps<{
  sessionId: number
  existingUdids: string[]
}>()

const emit = defineEmits<{ added: [udids: string[]] }>()
const visible = defineModel<boolean>({ default: false })

const deviceStore = useDeviceStore()
const selectedIds = ref<number[]>([])
const loading = ref(false)

const availableDevices = computed(() =>
  deviceStore.devices.filter(
    d => d.status === 'online' && !props.existingUdids.includes(d.udid)
  )
)

function cancel() {
  visible.value = false
  selectedIds.value = []
}

async function confirm() {
  loading.value = true
  try {
    await addSessionSlaves(props.sessionId, selectedIds.value)
    const added = selectedIds.value
      .map(id => deviceStore.devices.find(d => d.id === id)?.udid)
      .filter((u): u is string => !!u)
    emit('added', added)
    visible.value = false
    selectedIds.value = []
  } catch {
    ElMessage.error('添加从设备失败')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.device-row { padding: 6px 0; }
.udid { margin-left: 8px; font-size: 11px; color: #64748b; }
</style>

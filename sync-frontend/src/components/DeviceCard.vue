<template>
  <div
    class="device-card"
    :class="{ offline: device.status !== 'online', selected: modelValue }"
  >
    <div class="status-dot" :class="device.status === 'online' ? 'online' : 'offline'" />
    <div class="brand">{{ device.brand }}</div>
    <div class="model">{{ device.model }}</div>
    <div class="meta">Android {{ device.androidVersion }} · {{ device.resolutionW }}×{{ device.resolutionH }}</div>
    <div class="last-seen">最后在线:{{ lastSeenLabel }}</div>
    <div class="udid">{{ device.udid }}</div>
    <div class="card-footer">
      <el-checkbox
        v-if="device.status === 'online'"
        :model-value="modelValue"
        @change="(v: boolean) => emit('update:modelValue', v)"
      />
      <span v-else class="offline-label">离线</span>
      <el-button
        v-if="device.status === 'online'"
        size="small"
        type="primary"
        text
        @click.stop="router.push(`/devices/${device.id}/stream`)"
      >预览</el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import type { Device } from '../types'

const router = useRouter()
const props = withDefaults(defineProps<{ device: Device; modelValue?: boolean }>(), { modelValue: false })
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()

const lastSeenLabel = computed(() => {
  const ts = props.device.lastSeen
  if (!ts) return '—'
  const diffMs = Date.now() - new Date(ts).getTime()
  if (diffMs < 0) return '刚刚'
  const min = Math.floor(diffMs / 60000)
  if (min < 1) return '刚刚'
  if (min < 60) return `${min} 分钟前`
  const hr = Math.floor(min / 60)
  if (hr < 24) return `${hr} 小时前`
  return `${Math.floor(hr / 24)} 天前`
})
</script>

<style scoped>
.device-card {
  background: #0f172a;
  border: 1px solid #1e40af;
  border-radius: 8px;
  padding: 14px;
  position: relative;
  transition: border-color 0.2s;
}
.device-card.selected { border-color: #a78bfa; }
.device-card.offline { opacity: 0.5; border-color: #374151; }
.status-dot {
  position: absolute; top: 10px; right: 10px;
  width: 8px; height: 8px; border-radius: 50%;
}
.status-dot.online { background: #4ade80; }
.status-dot.offline { background: #ef4444; }
.brand { font-size: 11px; color: #64748b; }
.model { font-size: 14px; color: #e2e8f0; font-weight: 600; margin: 2px 0; }
.meta { font-size: 11px; color: #94a3b8; }
.last-seen { font-size: 11px; color: #64748b; margin-top: 2px; }
.udid { font-size: 10px; color: #475569; margin-top: 2px; }
.card-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 8px;
}
.offline-label { font-size: 11px; color: #ef4444; }
</style>

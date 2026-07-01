<template>
  <div class="device-screen" :class="{ master: isMaster }">
    <div class="header">
      <span class="label">
        <span v-if="isMaster" class="master-tag">MASTER</span>
        {{ device.brand }} {{ device.model }}
      </span>
      <span class="dot" :class="status" />
    </div>
    <div
      class="screen-area"
      :style="{ cursor: isMaster ? 'crosshair' : 'default' }"
      @click="onScreenClick"
    >
      <div v-if="status === 'offline'" class="offline-mask">设备离线</div>
      <div v-else class="placeholder">投屏画面</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import type { Device } from '../types'

const props = defineProps<{
  device: Device
  isMaster: boolean
  status: 'online' | 'offline'
}>()

const emit = defineEmits<{ tap: [x: number, y: number] }>()

function onScreenClick(e: MouseEvent) {
  if (!props.isMaster) return
  const rect = (e.currentTarget as HTMLElement).getBoundingClientRect()
  const x = (e.clientX - rect.left) / rect.width
  const y = (e.clientY - rect.top) / rect.height
  emit('tap', x, y)
}
</script>

<style scoped>
.device-screen {
  background: #0f172a;
  border: 1px solid #1e40af;
  border-radius: 8px;
  padding: 8px;
}
.device-screen.master { border-color: #e94560; border-width: 2px; }
.header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 6px;
  font-size: 11px;
  color: #94a3b8;
}
.master-tag {
  color: #e94560;
  font-weight: bold;
  margin-right: 4px;
}
.dot {
  width: 7px; height: 7px; border-radius: 50%;
}
.dot.online { background: #4ade80; }
.dot.offline { background: #ef4444; }
.screen-area {
  background: #111;
  min-height: 140px;
  border-radius: 4px;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
}
.offline-mask {
  position: absolute; inset: 0;
  background: rgba(127, 29, 29, 0.7);
  display: flex; align-items: center; justify-content: center;
  color: #fca5a5; font-size: 13px; border-radius: 4px;
}
.placeholder { color: #334155; font-size: 11px; }
</style>

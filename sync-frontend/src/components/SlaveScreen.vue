<template>
  <div class="slave-screen">
    <div class="screen-label">
      <span>{{ device?.brand }} {{ device?.model }}</span>
      <span class="dot" :class="onlineStatus" />
      <button class="remove-btn" @click="emit('remove', udid)" title="移除">×</button>
    </div>
    <div class="canvas-wrap">
      <canvas ref="canvasRef" class="stream-canvas" />
      <div v-if="scrcpyStatus !== 'streaming'" class="overlay">
        <span v-if="onlineStatus === 'offline'" class="err">设备离线</span>
        <span v-else-if="scrcpyStatus === 'connecting'">连接中…</span>
        <span v-else-if="scrcpyStatus === 'error'" class="err">连接失败</span>
        <span v-else>等待画面…</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import type { Device } from '../types'
import { useScrcpy } from '../composables/useScrcpy'

const props = defineProps<{
  udid: string
  device?: Device
  onlineStatus: 'online' | 'offline'
}>()

const emit = defineEmits<{ remove: [udid: string] }>()

const canvasRef = ref<HTMLCanvasElement>()
const { connect, status: scrcpyStatus } = useScrcpy()

onMounted(() => {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  connect(`${proto}://${location.host}/ws/scrcpy/${props.udid}`, canvasRef.value!)
})
</script>

<style scoped>
.slave-screen {
  display: flex;
  flex-direction: column;
  width: 220px;
  flex-shrink: 0;
  border: 1px solid #1e293b;
  border-radius: 8px;
  overflow: hidden;
  background: #0f172a;
}
.screen-label {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  font-size: 11px;
  color: #94a3b8;
  flex-shrink: 0;
}
.dot { width: 7px; height: 7px; border-radius: 50%; }
.dot.online { background: #4ade80; }
.dot.offline { background: #ef4444; }
.remove-btn {
  margin-left: auto;
  background: none; border: none; color: #475569;
  cursor: pointer; font-size: 14px; line-height: 1;
  padding: 0 2px;
}
.remove-btn:hover { color: #f87171; }
.canvas-wrap {
  flex: 1;
  min-height: 140px;
  position: relative;
  background: #000;
}
.stream-canvas { width: 100%; height: 100%; display: block; }
.overlay {
  position: absolute; inset: 0;
  display: flex; align-items: center; justify-content: center;
  background: rgba(0,0,0,0.65);
  font-size: 12px; color: #94a3b8;
}
.overlay .err { color: #f87171; }
</style>

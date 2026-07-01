<template>
  <div class="master-screen">
    <div class="screen-label">
      <span class="master-tag">MASTER</span>
      <span v-if="device">{{ device.brand }} {{ device.model }}</span>
      <span class="status-dot" :class="scrcpyStatus" />
    </div>
    <div class="canvas-wrap">
      <canvas ref="canvasRef" class="stream-canvas" />
      <div v-if="scrcpyStatus !== 'streaming'" class="overlay">
        <span v-if="scrcpyStatus === 'connecting'">连接中…</span>
        <span v-else-if="scrcpyStatus === 'error'" class="err">{{ errorMsg || '连接失败' }}</span>
        <span v-else>等待画面…</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, watch } from 'vue'
import type { Device } from '../types'
import { useScrcpy, type ScrcpyConfig } from '../composables/useScrcpy'
import { useGesture, type GestureEvent } from '../composables/useGesture'

const props = defineProps<{
  udid: string
  device?: Device
  scrcpyConfig?: ScrcpyConfig
}>()

const emit = defineEmits<{ gesture: [event: GestureEvent] }>()

const canvasRef = ref<HTMLCanvasElement>()
const { connect, status: scrcpyStatus, errorMsg, fps, captureFrame } = useScrcpy()

useGesture(canvasRef, (event) => emit('gesture', event))

function doConnect() {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  connect(`${proto}://${location.host}/ws/scrcpy/${props.udid}`, canvasRef.value!, props.scrcpyConfig)
}

onMounted(doConnect)
watch(() => props.scrcpyConfig, doConnect)

defineExpose({ captureFrame, fps })
</script>

<style scoped>
.master-screen {
  display: flex;
  flex-direction: column;
  height: 100%;
}
.screen-label {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  font-size: 12px;
  color: #94a3b8;
  flex-shrink: 0;
}
.master-tag {
  color: #e94560;
  font-weight: bold;
  font-size: 11px;
}
.status-dot {
  width: 7px; height: 7px; border-radius: 50%; margin-left: auto;
}
.status-dot.streaming { background: #4ade80; }
.status-dot.connecting { background: #facc15; }
.status-dot.error { background: #ef4444; }
.status-dot.idle { background: #475569; }
.canvas-wrap {
  flex: 1;
  position: relative;
  background: #000;
  cursor: crosshair;
  border-radius: 4px;
  overflow: hidden;
}
.stream-canvas {
  width: 100%;
  height: 100%;
  display: block;
  object-fit: contain;
}
.overlay {
  position: absolute; inset: 0;
  display: flex; align-items: center; justify-content: center;
  background: rgba(0,0,0,0.65);
  font-size: 14px; color: #94a3b8;
}
.overlay .err { color: #f87171; }
</style>

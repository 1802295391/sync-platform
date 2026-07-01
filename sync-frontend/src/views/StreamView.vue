<template>
  <div class="stream-view">
    <div class="stream-header">
      <el-button text @click="$router.back()">← 返回</el-button>
      <span class="device-title" v-if="device">
        {{ device.brand }} {{ device.model }}
        <span class="udid">{{ device.udid }}</span>
      </span>
      <span class="stream-status" :class="status">{{ statusLabel }}</span>
    </div>

    <div class="video-wrap">
      <canvas ref="canvasRef" class="stream-video" />
      <div v-if="status !== 'streaming'" class="overlay">
        <span v-if="status === 'connecting'">连接中…</span>
        <span v-else-if="status === 'error'" class="err">{{ errorMsg || '连接失败' }}</span>
        <span v-else>等待画面…</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { fetchStreamInfo } from '../api/devices'
import { useDeviceStore } from '../stores/useDeviceStore'
import { useScrcpy } from '../composables/useScrcpy'

const route = useRoute()
const deviceId = Number(route.params.id)

const deviceStore = useDeviceStore()
const device = computed(() => deviceStore.devices.find(d => d.id === deviceId))

const canvasRef = ref<HTMLCanvasElement>()
const { connect, status, errorMsg } = useScrcpy()

const statusLabel = computed(() => ({
  idle: '空闲',
  connecting: '连接中',
  streaming: '推流中',
  error: '错误'
}[status.value]))

onMounted(async () => {
  if (deviceStore.devices.length === 0) await deviceStore.fetchAll()
  try {
    const info = await fetchStreamInfo(deviceId)
    const wsUrl = info.wsUrl.startsWith('/')
      ? `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}${info.wsUrl}`
      : info.wsUrl
    connect(wsUrl, canvasRef.value!)
  } catch (e) {
    console.error('Failed to fetch stream info', e)
  }
})
</script>

<style scoped>
.stream-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: #0a0f1e;
  color: #e2e8f0;
}
.stream-header {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 10px 16px;
  border-bottom: 1px solid #1e293b;
  flex-shrink: 0;
}
.device-title {
  font-size: 14px;
  font-weight: 600;
}
.udid {
  font-size: 11px;
  color: #64748b;
  margin-left: 8px;
}
.stream-status {
  margin-left: auto;
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 4px;
}
.stream-status.streaming { background: #14532d; color: #4ade80; }
.stream-status.connecting { background: #1e3a5f; color: #60a5fa; }
.stream-status.error { background: #450a0a; color: #f87171; }
.stream-status.idle { background: #1e293b; color: #64748b; }
.video-wrap {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
  overflow: hidden;
}
.stream-video {
  max-width: 100%;
  max-height: 100%;
  display: block;
  background: #000;
  object-fit: contain;
}
.overlay {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0,0,0,0.6);
  font-size: 16px;
  color: #94a3b8;
}
.overlay .err { color: #f87171; }
</style>

<template>
  <div class="sync-canvas">
    <DeviceScreen
      v-for="item in deviceItems"
      :key="item.id"
      :device="item"
      :isMaster="item.id === masterDeviceId"
      :status="deviceStatusMap[item.id] ?? 'online'"
      @tap="(x, y) => emit('tap', x, y)"
    />
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import DeviceScreen from './DeviceScreen.vue'
import type { Device } from '../types'

const props = defineProps<{
  devices: Device[]
  masterDeviceId: number
  deviceStatusMap: Record<number, 'online' | 'offline'>
}>()

const emit = defineEmits<{ tap: [x: number, y: number] }>()

// 主控排首位
const deviceItems = computed(() => {
  const master = props.devices.find(d => d.id === props.masterDeviceId)
  const slaves = props.devices.filter(d => d.id !== props.masterDeviceId)
  return master ? [master, ...slaves] : slaves
})
</script>

<style scoped>
.sync-canvas {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 12px;
}
</style>

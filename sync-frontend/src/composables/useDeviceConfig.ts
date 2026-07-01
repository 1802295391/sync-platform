import { reactive, watch } from 'vue'

export interface DeviceConfig {
  maxSize: number   // 0 = native resolution, otherwise pixel limit on longest edge
  maxFps: number
}

const STORAGE_KEY = 'sync-device-config'

function load(): DeviceConfig {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (raw) {
      const parsed = JSON.parse(raw)
      if (typeof parsed.maxSize === 'number' && typeof parsed.maxFps === 'number') {
        return { maxSize: parsed.maxSize, maxFps: parsed.maxFps }
      }
    }
  } catch {}
  return { maxSize: 720, maxFps: 15 }
}

const config = reactive<DeviceConfig>(load())

watch(config, (v) => {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(v))
}, { deep: true })

export function useDeviceConfig() {
  return config
}

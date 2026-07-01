import { defineStore } from 'pinia'
import { ref } from 'vue'
import { fetchAllDevices } from '../api/devices'
import type { Device } from '../types'

export const useDeviceStore = defineStore('device', () => {
  const devices = ref<Device[]>([])
  const loading = ref(false)
  const error = ref<string | null>(null)

  async function fetchAll() {
    loading.value = true
    error.value = null
    try {
      devices.value = await fetchAllDevices()
    } catch {
      error.value = '获取设备列表失败'
    } finally {
      loading.value = false
    }
  }

  return { devices, loading, error, fetchAll }
})

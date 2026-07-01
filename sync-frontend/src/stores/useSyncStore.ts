import { defineStore } from 'pinia'
import { ref } from 'vue'
import { fetchDevices } from '../api/devices'
import type { SessionDetail } from '../types'

export const useSyncStore = defineStore('sync', () => {
  const currentSession = ref<SessionDetail | null>(null)
  const deviceStatusMap = ref<Record<number, 'online' | 'offline'>>({})
  let pollTimer: ReturnType<typeof setInterval> | null = null

  function loadSession(session: SessionDetail) {
    currentSession.value = session
    const allIds = [session.masterDeviceId, ...session.slaveDeviceIds]
    allIds.forEach(id => { deviceStatusMap.value[id] = 'online' })
  }

  function startPolling() {
    stopPolling()
    pollTimer = setInterval(async () => {
      if (!currentSession.value) return
      try {
        const online = await fetchDevices()
        const onlineIds = new Set(online.map(d => d.id))
        const allIds = [currentSession.value.masterDeviceId, ...currentSession.value.slaveDeviceIds]
        allIds.forEach(id => {
          deviceStatusMap.value[id] = onlineIds.has(id) ? 'online' : 'offline'
        })
      } catch {
        // 保持上次已知状态
      }
    }, 5000)
  }

  function stopPolling() {
    if (pollTimer) {
      clearInterval(pollTimer)
      pollTimer = null
    }
  }

  return { currentSession, deviceStatusMap, loadSession, startPolling, stopPolling }
})

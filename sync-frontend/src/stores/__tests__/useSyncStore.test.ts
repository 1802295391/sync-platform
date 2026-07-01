import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useSyncStore } from '../useSyncStore'
import * as devicesApi from '../../api/devices'
import type { SessionDetail, Device } from '../../types'

const mockSession: SessionDetail = {
  id: 1, name: '测试', masterDeviceId: 1, slaveDeviceIds: [2, 3],
  status: 'active', createdBy: 'admin', createdAt: '2026-05-19T00:00:00', closedAt: null
}

const onlineDevices: Device[] = [
  { id: 1, udid: 'a', model: 'A', brand: 'X', androidVersion: '13',
    resolutionW: 1080, resolutionH: 2400, agentId: 'ag1', status: 'online', lastSeen: null },
  { id: 2, udid: 'b', model: 'B', brand: 'Y', androidVersion: '13',
    resolutionW: 1080, resolutionH: 2400, agentId: 'ag1', status: 'online', lastSeen: null }
  // device 3 is absent = offline
]

describe('useSyncStore', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.useFakeTimers()
  })
  afterEach(() => { vi.restoreAllMocks(); vi.clearAllTimers(); vi.useRealTimers() })

  it('loadSession 初始化所有设备为 online', () => {
    const store = useSyncStore()
    store.loadSession(mockSession)
    expect(store.deviceStatusMap[1]).toBe('online')
    expect(store.deviceStatusMap[2]).toBe('online')
    expect(store.deviceStatusMap[3]).toBe('online')
  })

  it('startPolling 5s 后更新设备离线状态', async () => {
    vi.spyOn(devicesApi, 'fetchDevices').mockResolvedValue(onlineDevices)
    const store = useSyncStore()
    store.loadSession(mockSession)
    store.startPolling()
    await vi.advanceTimersByTimeAsync(5000)
    expect(store.deviceStatusMap[1]).toBe('online')
    expect(store.deviceStatusMap[2]).toBe('online')
    expect(store.deviceStatusMap[3]).toBe('offline')
  })

  it('stopPolling 后不再更新状态', async () => {
    const fetchSpy = vi.spyOn(devicesApi, 'fetchDevices').mockResolvedValue(onlineDevices)
    const store = useSyncStore()
    store.loadSession(mockSession)
    store.startPolling()
    store.stopPolling()
    await vi.advanceTimersByTimeAsync(10000)
    expect(fetchSpy).not.toHaveBeenCalled()
  })
})

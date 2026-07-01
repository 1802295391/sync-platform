import { describe, it, expect, vi, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useDeviceStore } from '../useDeviceStore'
import * as devicesApi from '../../api/devices'
import type { Device } from '../../types'

const mockDevices: Device[] = [
  { id: 1, udid: 'abc', model: 'Note 12', brand: 'Xiaomi', androidVersion: '13',
    resolutionW: 1080, resolutionH: 2400, agentId: 'agent-1', status: 'online', lastSeen: null }
]

describe('useDeviceStore', () => {
  beforeEach(() => { setActivePinia(createPinia()) })

  it('初始 devices 为空数组', () => {
    const store = useDeviceStore()
    expect(store.devices).toEqual([])
  })

  it('fetchAll 成功后更新 devices', async () => {
    vi.spyOn(devicesApi, 'fetchAllDevices').mockResolvedValue(mockDevices)
    const store = useDeviceStore()
    await store.fetchAll()
    expect(store.devices).toEqual(mockDevices)
    expect(store.loading).toBe(false)
  })

  it('fetchAll 失败后设置 error', async () => {
    vi.spyOn(devicesApi, 'fetchAllDevices').mockRejectedValue(new Error('network'))
    const store = useDeviceStore()
    await store.fetchAll()
    expect(store.error).toBe('获取设备列表失败')
    expect(store.devices).toEqual([])
  })
})

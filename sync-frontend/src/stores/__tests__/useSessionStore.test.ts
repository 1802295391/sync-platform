import { describe, it, expect, vi, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useSessionStore } from '../useSessionStore'
import * as sessionsApi from '../../api/sessions'
import type { SyncSession } from '../../types'

const mockSession: SyncSession = {
  id: 1, name: '测试会话', masterDeviceId: 1, status: 'active',
  createdBy: 'admin', createdAt: '2026-05-19T00:00:00', closedAt: null
}

describe('useSessionStore', () => {
  beforeEach(() => { setActivePinia(createPinia()) })

  it('create 返回带 slaveDeviceIds 的 SessionDetail', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    const store = useSessionStore()
    const detail = await store.create({
      name: '测试会话', masterDeviceId: 1, slaveDeviceIds: [2, 3], createdBy: 'admin'
    })
    expect(detail.slaveDeviceIds).toEqual([2, 3])
    expect(detail.id).toBe(1)
  })

  it('create 后 sessions 列表包含新会话', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    const store = useSessionStore()
    await store.create({
      name: '测试会话', masterDeviceId: 1, slaveDeviceIds: [2], createdBy: 'admin'
    })
    expect(store.sessions).toHaveLength(1)
    expect(store.sessions[0].slaveDeviceIds).toEqual([2])
  })

  it('close 将会话状态更新为 closed', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    vi.spyOn(sessionsApi, 'closeSession').mockResolvedValue(undefined)
    const store = useSessionStore()
    await store.create({ name: '测试', masterDeviceId: 1, slaveDeviceIds: [2], createdBy: 'admin' })
    await store.close(1)
    expect(store.sessions[0].status).toBe('closed')
  })

  it('getDetail 按 id 返回会话详情', async () => {
    vi.spyOn(sessionsApi, 'createSession').mockResolvedValue(mockSession)
    const store = useSessionStore()
    await store.create({ name: '测试', masterDeviceId: 1, slaveDeviceIds: [2], createdBy: 'admin' })
    expect(store.getDetail(1)?.slaveDeviceIds).toEqual([2])
    expect(store.getDetail(99)).toBeUndefined()
  })
})

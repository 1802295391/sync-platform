import { defineStore } from 'pinia'
import { ref } from 'vue'
import { fetchSessions, createSession, closeSession } from '../api/sessions'
import type { SessionDetail, CreateSessionRequest } from '../types'

export const useSessionStore = defineStore('session', () => {
  const sessions = ref<SessionDetail[]>([])
  const loading = ref(false)
  const error = ref<string | null>(null)

  async function fetchAll() {
    loading.value = true
    error.value = null
    try {
      const raw = await fetchSessions()
      sessions.value = raw.map(s => {
        const existing = sessions.value.find(e => e.id === s.id)
        return { ...s, slaveDeviceIds: existing?.slaveDeviceIds ?? [] }
      })
    } catch {
      error.value = '获取会话列表失败'
    } finally {
      loading.value = false
    }
  }

  async function create(req: CreateSessionRequest): Promise<SessionDetail> {
    const session = await createSession(req)
    const detail: SessionDetail = { ...session, slaveDeviceIds: req.slaveDeviceIds }
    sessions.value.unshift(detail)
    return detail
  }

  async function close(id: number) {
    await closeSession(id)
    const s = sessions.value.find(s => s.id === id)
    if (s) s.status = 'closed'
  }

  function getDetail(id: number): SessionDetail | undefined {
    return sessions.value.find(s => s.id === id)
  }

  return { sessions, loading, error, fetchAll, create, close, getDetail }
})

import { ref, onUnmounted } from 'vue'
import type { ActionMessage } from '../types'

type WsStatus = 'disconnected' | 'connecting' | 'connected' | 'error'

export function useSyncWs() {
  const status = ref<WsStatus>('disconnected')
  let ws: WebSocket | null = null
  let retryCount = 0
  let retryTimer: ReturnType<typeof setTimeout> | null = null

  function _connect(sessionId: string) {
    status.value = 'connecting'
    ws = new WebSocket('/ws/sync')

    ws.onopen = () => {
      status.value = 'connected'
      retryCount = 0
    }

    ws.onclose = () => {
      if (status.value !== 'disconnected') {
        status.value = 'disconnected'
        _retry(sessionId)
      }
    }

    ws.onerror = () => {
      status.value = 'error'
      ws?.close()
    }
  }

  function _retry(sessionId: string) {
    if (retryCount >= 3) return
    const delay = Math.pow(2, retryCount) * 1000
    retryTimer = setTimeout(() => {
      retryCount++
      _connect(sessionId)
    }, delay)
  }

  function connect(sessionId: string) {
    retryCount = 0
    _connect(sessionId)
  }

  function disconnect() {
    if (retryTimer) clearTimeout(retryTimer)
    retryCount = 3
    ws?.close()
    ws = null
    status.value = 'disconnected'
  }

  function send(action: ActionMessage) {
    if (status.value !== 'connected' || !ws) {
      console.warn('[useSyncWs] not connected, dropping:', action.type)
      return
    }
    ws.send(JSON.stringify(action))
  }

  onUnmounted(() => disconnect())

  return { connect, disconnect, send, status }
}

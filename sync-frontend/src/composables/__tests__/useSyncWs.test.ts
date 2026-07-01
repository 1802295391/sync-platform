import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { defineComponent, nextTick } from 'vue'
import { useSyncWs } from '../useSyncWs'

// Mock WebSocket
class MockWebSocket {
  static instances: MockWebSocket[] = []
  url: string
  onopen: (() => void) | null = null
  onclose: (() => void) | null = null
  onerror: (() => void) | null = null
  readyState = 0
  sentMessages: string[] = []

  constructor(url: string) {
    this.url = url
    MockWebSocket.instances.push(this)
  }
  send(data: string) { this.sentMessages.push(data) }
  close() { this.onclose?.() }
  simulateOpen() { this.readyState = 1; this.onopen?.() }
  simulateError() { this.onerror?.() }
}

vi.stubGlobal('WebSocket', MockWebSocket)

describe('useSyncWs', () => {
  beforeEach(() => { MockWebSocket.instances = [] })
  afterEach(() => { vi.restoreAllMocks() })

  it('初始状态为 disconnected', () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    expect(wrapper.vm.status).toBe('disconnected')
  })

  it('connect 后状态变为 connecting', () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    expect(wrapper.vm.status).toBe('connecting')
  })

  it('WebSocket onopen 后状态变为 connected', async () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    MockWebSocket.instances[0].simulateOpen()
    await nextTick()
    expect(wrapper.vm.status).toBe('connected')
  })

  it('connected 时 send 发送序列化消息', async () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    MockWebSocket.instances[0].simulateOpen()
    await nextTick()
    wrapper.vm.send({ sessionId: '42', type: 'TAP', x: 0.5, y: 0.3, ts: 1000 })
    expect(MockWebSocket.instances[0].sentMessages).toHaveLength(1)
    expect(JSON.parse(MockWebSocket.instances[0].sentMessages[0])).toMatchObject({ type: 'TAP', x: 0.5 })
  })

  it('未连接时 send 静默丢弃', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.send({ sessionId: '42', type: 'TAP', x: 0.5, y: 0.3, ts: 1000 })
    expect(warn).toHaveBeenCalled()
    expect(MockWebSocket.instances).toHaveLength(0)
  })

  it('disconnect 后状态变为 disconnected', async () => {
    const wrapper = mount(defineComponent({
      setup() { return useSyncWs() },
      template: '<div/>'
    }))
    wrapper.vm.connect('42')
    MockWebSocket.instances[0].simulateOpen()
    await nextTick()
    wrapper.vm.disconnect()
    expect(wrapper.vm.status).toBe('disconnected')
  })
})

import { describe, it, expect, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import DeviceScreen from '../DeviceScreen.vue'
import type { Device } from '../../types'

const mockDevice: Device = {
  id: 1, udid: 'abc', model: 'Note 12', brand: 'Xiaomi', androidVersion: '13',
  resolutionW: 1080, resolutionH: 2400, agentId: 'ag1', status: 'online', lastSeen: null
}

describe('DeviceScreen', () => {
  it('主控设备点击时发出 tap 事件含相对坐标', async () => {
    const wrapper = mount(DeviceScreen, {
      props: { device: mockDevice, isMaster: true, status: 'online' }
    })
    const screenArea = wrapper.find('.screen-area')
    // 模拟 getBoundingClientRect 返回 200×400 的区域，左上角在 (0,0)
    vi.spyOn(screenArea.element, 'getBoundingClientRect').mockReturnValue({
      left: 0, top: 0, width: 200, height: 400,
      right: 200, bottom: 400, x: 0, y: 0, toJSON: () => {}
    } as DOMRect)
    await screenArea.trigger('click', { clientX: 100, clientY: 200 })
    expect(wrapper.emitted('tap')).toBeTruthy()
    const [x, y] = wrapper.emitted('tap')![0] as [number, number]
    expect(x).toBeCloseTo(0.5)
    expect(y).toBeCloseTo(0.5)
  })

  it('从设备点击时不发出 tap 事件', async () => {
    const wrapper = mount(DeviceScreen, {
      props: { device: mockDevice, isMaster: false, status: 'online' }
    })
    await wrapper.find('.screen-area').trigger('click')
    expect(wrapper.emitted('tap')).toBeFalsy()
  })

  it('离线时显示离线遮罩', () => {
    const wrapper = mount(DeviceScreen, {
      props: { device: mockDevice, isMaster: false, status: 'offline' }
    })
    expect(wrapper.find('.offline-mask').exists()).toBe(true)
  })
})

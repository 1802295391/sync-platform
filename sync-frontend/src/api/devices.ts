import http from './http'
import type { Device, StreamInfo } from '../types'

export const fetchDevices = (): Promise<Device[]> =>
  http.get<Device[]>('/devices').then(r => r.data)

export const fetchAllDevices = (): Promise<Device[]> =>
  http.get<Device[]>('/devices/all').then(r => r.data)

export const probeDevices = (): Promise<{ synced: number }> =>
  http.post<{ synced: number }>('/devices/sync').then(r => r.data)

export const fetchStreamUrl = (udid: string): Promise<string> =>
  http.get<{ streamUrl: string }>(`/devices/${udid}/stream-url`).then(r => r.data.streamUrl)

export const fetchStreamInfo = (deviceId: number): Promise<StreamInfo> =>
  http.get<StreamInfo>(`/devices/${deviceId}/stream-info`).then(r => r.data)

export const getScreenshot = (udid: string): Promise<string> =>
  http.get<{ image: string }>(`/devices/${udid}/screenshot`).then(r => r.data.image)

export const tapDevice = (udid: string, x: number, y: number): Promise<void> =>
  http.post(`/devices/${udid}/tap`, { x, y }).then(() => undefined)

export const swipeDevice = (udid: string, x: number, y: number, x2: number, y2: number, duration = 300): Promise<void> =>
  http.post(`/devices/${udid}/swipe`, { x, y, x2, y2, duration }).then(() => undefined)

export const longPressDevice = (
  udid: string,
  x: number,
  y: number,
  duration: number,
): Promise<void> =>
  http.post(`/devices/${udid}/longpress`, { x, y, duration }).then(() => undefined)

export const touchEvent = (
  udid: string,
  type: 'TOUCH_DOWN' | 'TOUCH_MOVE' | 'TOUCH_UP',
  x: number,
  y: number,
  duration?: number,
): Promise<void> =>
  http.post(`/devices/${udid}/touch-event`, { type, x, y, duration }).then(() => undefined)

export const inputText = (udid: string, text: string): Promise<void> =>
  http.post(`/devices/${udid}/input-text`, { text }).then(() => undefined)

export const sendKeyEvent = (udid: string, keyCode: number): Promise<void> =>
  http.post(`/devices/${udid}/keyevent`, { keyCode }).then(() => undefined)

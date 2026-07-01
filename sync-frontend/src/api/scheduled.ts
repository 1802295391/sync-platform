import http from './http'
import type { ScheduledTask } from '../types'

export interface CreateScheduledTaskPayload {
  name: string
  targetType: 'suite' | 'script'
  targetId: number
  cron: string
  targetUdids: string[]
}

export const listScheduledTasks = (): Promise<ScheduledTask[]> =>
  http.get<ScheduledTask[]>('/scheduled-tasks').then(r => r.data)

export const createScheduledTask = (p: CreateScheduledTaskPayload): Promise<ScheduledTask> =>
  http.post<ScheduledTask>('/scheduled-tasks', p).then(r => r.data)

export const deleteScheduledTask = (id: number): Promise<void> =>
  http.delete(`/scheduled-tasks/${id}`).then(() => undefined)

export const setScheduledTaskEnabled = (id: number, enabled: boolean): Promise<ScheduledTask> =>
  http.patch<ScheduledTask>(`/scheduled-tasks/${id}/enabled`, { enabled }).then(r => r.data)

import http from './http'
import type { SyncSession, CreateSessionRequest } from '../types'

export const fetchSessions = (): Promise<SyncSession[]> =>
  http.get<SyncSession[]>('/sessions').then(r => r.data)

export const createSession = (req: CreateSessionRequest): Promise<SyncSession> =>
  http.post<SyncSession>('/sessions', req).then(r => r.data)

export const closeSession = (id: number): Promise<void> =>
  http.post(`/sessions/${id}/close`).then(() => undefined)

export const addSessionSlaves = (id: number, deviceIds: number[]): Promise<void> =>
  http.post(`/sessions/${id}/slaves`, { deviceIds }).then(() => undefined)

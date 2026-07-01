import http from './http'
import type { ReplayScript, CreateScriptRequest, UpdateScriptRequest, ReplayRunStatus, ScriptStep, ReplayRun, ReplayRound, ReplayStepLog } from '../types'

export const listScripts = (): Promise<ReplayScript[]> =>
  http.get<ReplayScript[]>('/replay/scripts').then(r => r.data)

export const createScript = (req: CreateScriptRequest): Promise<ReplayScript> =>
  http.post<ReplayScript>('/replay/scripts', req).then(r => r.data)

export const deleteScript = (id: number): Promise<void> =>
  http.delete(`/replay/scripts/${id}`).then(() => undefined)

export const updateScript = (id: number, req: UpdateScriptRequest): Promise<ReplayScript> =>
  http.put<ReplayScript>(`/replay/scripts/${id}`, req).then(r => r.data)

export const startReplay = (id: number, targetUdid: string, repeatCount = 1): Promise<{ runId: string }> =>
  http.post<{ status: string; scriptId: string; runId: string }>(`/replay/scripts/${id}/replay`, { targetUdid, repeatCount })
    .then(r => ({ runId: r.data.runId }))

export const getRunStatus = (runId: string): Promise<ReplayRunStatus> =>
  http.get<ReplayRunStatus>(`/replay/run/${runId}`).then(r => r.data)

/**
 * Fetches the original full-resolution PNG for one step screenshot.
 * Returns an object URL suitable for use as <img src>.
 * Caller is responsible for calling URL.revokeObjectURL() when done.
 */
export const getStepImage = (
  runId: string,
  stepIdx: number,
  side: 'before' | 'after',
): Promise<string> =>
  http
    .get(`/replay/run/${runId}/step/${stepIdx}/image`, {
      params: { side },
      responseType: 'blob',
    })
    .then(r => URL.createObjectURL(r.data))

export const getScriptSteps = (scriptId: number): Promise<ScriptStep[]> =>
  http.get<ScriptStep[]>(`/replay/scripts/${scriptId}/steps`).then(r => r.data)

// ── Task management ───────────────────────────────────────────────────────────

export const listTasks = (): Promise<ReplayRun[]> =>
  http.get<ReplayRun[]>('/replay/tasks').then(r => r.data)

export const getTask = (runId: string): Promise<{ run: ReplayRun; rounds: ReplayRound[] }> =>
  http.get<{ run: ReplayRun; rounds: ReplayRound[] }>(`/replay/tasks/${runId}`).then(r => r.data)

export const stopTask = (runId: string): Promise<void> =>
  http.post(`/replay/tasks/${runId}/stop`).then(() => undefined)

export const deleteTask = (runId: string): Promise<void> =>
  http.delete(`/replay/tasks/${runId}`).then(() => undefined)

export const getReport = (runId: string): Promise<{ run: ReplayRun; rounds: ReplayRound[]; logs: ReplayStepLog[] }> =>
  http.get(`/replay/tasks/${runId}/report`).then(r => r.data)

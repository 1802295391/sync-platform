import http from './http'
import type { SuiteSummary, SuiteDetail, SuiteRun, SuiteRunDetail } from '../types'

export const listSuites = (): Promise<SuiteSummary[]> =>
  http.get<SuiteSummary[]>('/replay/suites').then(r => r.data)

export const getSuite = (id: number): Promise<SuiteDetail> =>
  http.get<SuiteDetail>(`/replay/suites/${id}`).then(r => r.data)

export const createSuite = (name: string, scriptIds: number[]): Promise<{ id: number }> =>
  http.post<{ id: number; name: string }>('/replay/suites', { name, scriptIds }).then(r => r.data)

export const updateSuite = (id: number, name: string, scriptIds: number[]): Promise<void> =>
  http.put(`/replay/suites/${id}`, { name, scriptIds }).then(() => undefined)

export const deleteSuite = (id: number): Promise<void> =>
  http.delete(`/replay/suites/${id}`).then(() => undefined)

export const runSuite = (id: number, targetUdids: string[]): Promise<{ suiteRunId: string }> =>
  http.post<{ suiteRunId: string }>(`/replay/suites/${id}/run`, { targetUdids }).then(r => r.data)

export const listSuiteRuns = (): Promise<SuiteRun[]> =>
  http.get<SuiteRun[]>('/replay/suite-runs').then(r => r.data)

export const getSuiteRun = (suiteRunId: string): Promise<SuiteRunDetail> =>
  http.get<SuiteRunDetail>(`/replay/suite-runs/${suiteRunId}`).then(r => r.data)

export const stopSuiteRun = (suiteRunId: string): Promise<void> =>
  http.post(`/replay/suite-runs/${suiteRunId}/stop`).then(() => undefined)

export const deleteSuiteRun = (suiteRunId: string): Promise<void> =>
  http.delete(`/replay/suite-runs/${suiteRunId}`).then(() => undefined)

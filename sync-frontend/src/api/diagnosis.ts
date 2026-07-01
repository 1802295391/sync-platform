import http from './http'
import type { DiagnosisEvalResult } from '../types'

export const labelDiagnosis = (stepLogId: number, label: string): Promise<void> =>
  http.put(`/diagnosis/${stepLogId}/label`, { label }).then(() => undefined)

export const getDiagnosisEval = (): Promise<DiagnosisEvalResult> =>
  http.get<DiagnosisEvalResult>('/diagnosis/eval').then(r => r.data)

/** 可标注的根因枚举(与后端 DiagnosisCategory 一致)。 */
export const DIAGNOSIS_CATEGORIES = [
  'APP_CRASH', 'POPUP_INTERCEPT', 'NETWORK_ERROR', 'WRONG_PAGE',
  'TARGET_MISSING', 'ASSERTION_MISMATCH', 'UNKNOWN',
] as const

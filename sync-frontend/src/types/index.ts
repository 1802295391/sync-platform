export interface Device {
  id: number
  udid: string
  model: string
  brand: string
  androidVersion: string
  resolutionW: number
  resolutionH: number
  agentId: string
  status: string
  lastSeen: string | null
}

export interface SyncSession {
  id: number
  name: string
  masterDeviceId: number
  status: string
  createdBy: string
  createdAt: string
  closedAt: string | null
}

// 前端扩展：创建会话时合并存储从设备 ID（后端 SyncSession 实体不含此字段）
export interface SessionDetail extends SyncSession {
  slaveDeviceIds: number[]
}

export type ActionType = 'TAP' | 'SWIPE' | 'LONG_PRESS' | 'KEY_EVENT' | 'INPUT_EVENT' | 'UNLOCK' | 'TOUCH_DOWN' | 'TOUCH_MOVE' | 'TOUCH_UP'

export interface ActionMessage {
  sessionId: string
  type: ActionType
  x: number       // 相对坐标 0~1
  y: number
  x2?: number     // SWIPE 终点
  y2?: number
  duration?: number
  text?: string   // INPUT_EVENT
  keyCode?: number // KEY_EVENT
  ts: number
  masterOnly?: boolean  // OCR 模式：仅主机执行，从机通过 REST tap 接口单独处理
  slaveOnly?: boolean   // 仅从机执行（KEY_EVENT/INPUT_EVENT 广播、滑动坐标重放）
}

export interface CreateSessionRequest {
  name: string
  masterDeviceId: number
  slaveDeviceIds: number[]
  createdBy: string
}

export interface OcrClickResponse {
  found: boolean
  x: number
  y: number
}

export interface NearestTextResponse {
  found: boolean
  text: string
  x: number
  y: number
}

export interface OcrItem {
  text: string
  x: number
  y: number
}

export interface ScanAllResponse {
  items: OcrItem[]
}

export interface StreamInfo {
  wsUrl: string
  width: number
  height: number
}

// ── Record & Replay ──────────────────────────────────────────────────────────

export type ReplayStepType = 'TAP_TEXT' | 'TAP_IMAGE' | 'SWIPE' | 'KEY_EVENT' | 'INPUT_EVENT' | 'WAIT' | 'LONG_PRESS' | 'ASSERT'

export interface RecordedStep {
  type: ReplayStepType
  textTarget?: string
  imageTpl?: string    // base64, for TAP_IMAGE steps
  hintX: number
  hintY: number
  x2?: number
  y2?: number
  durationMs?: number
  keyCode?: number
  inputText?: string
  assertTexts?: string[]   // ASSERT step: expected texts
}

export interface ReplayScript {
  id: number
  name: string
  deviceUdid: string
  createdAt: string
}

export interface CreateScriptRequest {
  name: string
  deviceUdid: string
  steps: RecordedStep[]
}

/** PUT /replay/scripts/{id} 请求体:携带每步 id 用于后端保留 imageTpl */
export interface UpdateStepPayload {
  id?: number
  type: ReplayStepType
  textTarget?: string
  hintX: number
  hintY: number
  x2?: number
  y2?: number
  durationMs?: number
  keyCode?: number
  inputText?: string
  assertTexts?: string[]
}

export interface UpdateScriptRequest {
  name: string
  deviceUdid: string
  steps: UpdateStepPayload[]
}

export interface ReplayRunStatus {
  runId: string
  scriptId: number
  targetUdid: string
  status: 'running' | 'done' | 'error'
  totalSteps: number
  currentStep: number   // 0-based; -1 = not started
  currentStepDesc: string
}

/** Backend ReplayStep projection — imageTpl excluded by the DTO. */
export interface ScriptStep {
  id:          number
  stepOrder:   number
  type:        ReplayStepType
  textTarget?: string
  hintX:       number
  hintY:       number
  x2:          number
  y2:          number
  durationMs:  number
  keyCode?:    number
  inputText?:  string
  assertTexts?: string
}

/** Replay task (one start = one ReplayRun, N rounds) */
export interface ReplayRun {
  id:           number
  runId:        string
  scriptId:     number
  scriptName:   string
  targetUdid:   string
  repeatCount:  number
  status:       'running' | 'done' | 'error' | 'stopped'
  passedRounds: number
  failedRounds: number
  startedAt:    string
  finishedAt:   string | null
}

/** One round within a ReplayRun */
export interface ReplayRound {
  id:         number
  runId:      string
  roundIdx:   number
  status:     'running' | 'passed' | 'failed'
  failReason: string | null
  startedAt:  string
  finishedAt: string | null
}

/** Persisted step log entry */
export interface ReplayStepLog {
  id:          number
  runId:       string
  stepIdx:     number
  roundIdx:    number
  actionType:  string
  params:      string | null
  status:      'ok' | 'error'
  durationMs:  number
  executedAt:  string
  debugLog:    string | null
  failureImg?: string | null   // base64 JPEG，重试用尽后最终失败现场截图
  diagCategory?:    string | null
  diagBucket?:      'ENV' | 'REAL' | 'UNKNOWN' | null
  diagConfidence?:  number | null
  diagExplanation?: string | null
  diagSuggestion?:  string | null
  diagLabel?:       string | null
}

export interface ConfusionCell {
  predicted: string
  actual:    string
  count:     number
}

export interface DiagnosisEvalResult {
  total:          number
  correct:        number
  accuracy:       number
  bucketCorrect:  number
  bucketAccuracy: number
  matrix:         ConfusionCell[]
}

// ── Test Suite & 并行回放 ──────────────────────────────────────────────────────

export interface SuiteSummary {
  id: number
  name: string
  createdAt: string
  scriptCount: number
}

export interface SuiteDetail {
  id: number
  name: string
  createdAt: string
  scriptIds: number[]
}

export interface SuiteRun {
  id: number
  suiteRunId: string
  suiteId: number
  suiteName: string
  status: 'running' | 'done' | 'stopped'
  totalDevices: number
  startedAt: string
  finishedAt: string | null
}

export interface SuiteDeviceRun {
  id: number
  suiteRunId: string
  targetUdid: string
  status: 'running' | 'passed' | 'failed' | 'stopped'
  passedScripts: number
  failedScripts: number
  failReason: string | null
  startedAt: string
  finishedAt: string | null
}

export interface SuiteRunDeviceDetail {
  deviceRun: SuiteDeviceRun
  scriptRuns: ReplayRun[]
}

export interface SuiteRunDetail {
  suiteRun: SuiteRun
  devices: SuiteRunDeviceDetail[]
}

export interface ScheduledTask {
  id: number
  name: string
  targetType: 'suite' | 'script'
  targetId: number
  cron: string
  targetUdids: string        // 后端返回逗号分隔串
  enabled: boolean
  nextFireAt: string | null
  lastFireAt: string | null
  createdAt: string
}

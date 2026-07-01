<template>
  <div class="eval-view">
    <div class="eval-header">
      <div>
        <h2>诊断评估</h2>
        <p class="eval-sub">基于已人工标注的失败样本,衡量 AI 根因诊断的准确率</p>
      </div>
      <el-button class="refresh-btn" :loading="loading" @click="load">刷新</el-button>
    </div>

    <div class="metric-row">
      <div class="metric-card">
        <div class="metric-icon metric-icon--samples">∑</div>
        <div class="metric-body">
          <div class="metric-num">{{ data?.total ?? 0 }}</div>
          <div class="metric-label">已标注样本</div>
        </div>
      </div>

      <div class="metric-card metric-card--accent">
        <div class="metric-body">
          <div class="metric-num">{{ pct(data?.bucketAccuracy) }}</div>
          <div class="metric-label">分流准确率(ENV / REAL)</div>
        </div>
        <div class="metric-bar">
          <div class="metric-bar-fill metric-bar-fill--accent" :style="{ width: barWidth(data?.bucketAccuracy) }" />
        </div>
      </div>

      <div class="metric-card">
        <div class="metric-body">
          <div class="metric-num">{{ pct(data?.accuracy) }}</div>
          <div class="metric-label">分类准确率(细分根因)</div>
        </div>
        <div class="metric-bar">
          <div class="metric-bar-fill" :style="{ width: barWidth(data?.accuracy) }" />
        </div>
      </div>

      <div class="metric-card">
        <div class="metric-body">
          <div class="metric-num">{{ data?.correct ?? 0 }}<span class="metric-denom">/ {{ data?.total ?? 0 }}</span></div>
          <div class="metric-label">分类命中数</div>
        </div>
      </div>
    </div>

    <div class="matrix-panel">
      <div class="panel-title">混淆矩阵<span class="panel-hint">行 = AI 预测,列 = 人工标注真值,对角线为命中</span></div>

      <div v-if="axes.length" class="matrix-scroll">
        <table class="matrix">
          <thead>
            <tr>
              <th class="corner"><span class="corner-pred">预测 ↓</span><span class="corner-act">真值 →</span></th>
              <th v-for="a in axes" :key="`h-${a}`" class="axis-col">{{ shortLabel(a) }}</th>
              <th class="total-col">行计</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="p in axes" :key="`r-${p}`">
              <th class="axis-row">{{ shortLabel(p) }}</th>
              <td
                v-for="a in axes"
                :key="`c-${p}-${a}`"
                class="cell"
                :class="cellClass(p, a)"
                :style="cellStyle(p, a)"
              >{{ countOf(p, a) || '' }}</td>
              <td class="row-total">{{ rowTotal(p) }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-else class="empty-state">
        <div class="empty-icon">◍</div>
        <div class="empty-title">暂无标注数据</div>
        <div class="empty-desc">在「回放脚本」报告里给失败步骤选择真实根因后,这里才会出现统计。</div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { getDiagnosisEval } from '../api/diagnosis'
import type { DiagnosisEvalResult } from '../types'
import { ElMessage } from 'element-plus'

const data = ref<DiagnosisEvalResult | null>(null)
const loading = ref(false)

function pct(v?: number | null): string {
  return v == null ? '—' : `${(v * 100).toFixed(1)}%`
}
function barWidth(v?: number | null): string {
  return v == null ? '0%' : `${Math.round(v * 100)}%`
}
function shortLabel(cat: string): string {
  const map: Record<string, string> = {
    APP_CRASH: '应用崩溃',
    POPUP_INTERCEPT: '弹窗拦截',
    NETWORK_ERROR: '网络异常',
    WRONG_PAGE: '页面错误',
    TARGET_MISSING: '目标缺失',
    ASSERTION_MISMATCH: '断言不符',
    UNKNOWN: '未知',
  }
  return map[cat] ?? cat
}

const axes = computed<string[]>(() => {
  const set = new Set<string>()
  for (const c of data.value?.matrix ?? []) {
    if (c.predicted) set.add(c.predicted)
    if (c.actual) set.add(c.actual)
  }
  const order = ['APP_CRASH', 'POPUP_INTERCEPT', 'NETWORK_ERROR', 'WRONG_PAGE', 'TARGET_MISSING', 'ASSERTION_MISMATCH', 'UNKNOWN']
  return order.filter(o => set.has(o)).concat([...set].filter(s => !order.includes(s)))
})

const cellMap = computed<Record<string, number>>(() => {
  const m: Record<string, number> = {}
  for (const c of data.value?.matrix ?? []) m[`${c.predicted}|${c.actual}`] = c.count
  return m
})
const maxCount = computed(() => Math.max(1, ...Object.values(cellMap.value)))

function countOf(pred: string, act: string): number {
  return cellMap.value[`${pred}|${act}`] ?? 0
}
function rowTotal(pred: string): number {
  return axes.value.reduce((s, a) => s + countOf(pred, a), 0)
}
function cellClass(pred: string, act: string): string {
  const n = countOf(pred, act)
  if (n === 0) return 'cell--empty'
  return pred === act ? 'cell--hit' : 'cell--miss'
}
function cellStyle(pred: string, act: string): Record<string, string> {
  const n = countOf(pred, act)
  if (n === 0) return {}
  const intensity = 0.18 + 0.55 * (n / maxCount.value)
  const rgb = pred === act ? '52, 211, 153' : '248, 113, 113'
  return { background: `rgba(${rgb}, ${intensity.toFixed(2)})` }
}

async function load() {
  loading.value = true
  try {
    data.value = await getDiagnosisEval()
  } catch {
    ElMessage.error('加载评估数据失败')
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.eval-view { color: #e2e8f0; }

.eval-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 24px;
}
.eval-header h2 { margin: 0; font-size: 22px; color: #f1f5f9; }
.eval-sub { margin: 6px 0 0; font-size: 13px; color: #64748b; }
.refresh-btn {
  background: #1e293b;
  border: 1px solid #334155;
  color: #cbd5e1;
}
.refresh-btn:hover { background: #283549; border-color: #a78bfa; color: #fff; }

/* ── Metric cards ── */
.metric-row {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
  margin-bottom: 24px;
}
.metric-card {
  background: #1a1f35;
  border: 1px solid #25304d;
  border-radius: 12px;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 104px;
}
.metric-card--accent {
  background: linear-gradient(135deg, #2a2150 0%, #1a1f35 100%);
  border-color: #4c3a8a;
}
.metric-icon {
  width: 36px; height: 36px;
  border-radius: 9px;
  display: flex; align-items: center; justify-content: center;
  font-size: 18px; font-weight: 700;
}
.metric-icon--samples { background: #334155; color: #a78bfa; }
.metric-body { display: flex; flex-direction: column; gap: 4px; }
.metric-num { font-size: 30px; font-weight: 700; color: #f8fafc; line-height: 1.1; }
.metric-denom { font-size: 16px; font-weight: 500; color: #64748b; margin-left: 4px; }
.metric-label { font-size: 12.5px; color: #94a3b8; }
.metric-bar { height: 5px; border-radius: 3px; background: #25304d; overflow: hidden; }
.metric-bar-fill { height: 100%; background: #38bdf8; border-radius: 3px; transition: width .4s; }
.metric-bar-fill--accent { background: linear-gradient(90deg, #a78bfa, #c4b5fd); }

/* ── Matrix ── */
.matrix-panel {
  background: #1a1f35;
  border: 1px solid #25304d;
  border-radius: 12px;
  padding: 20px;
}
.panel-title { font-size: 15px; font-weight: 600; color: #e2e8f0; margin-bottom: 16px; }
.panel-hint { font-size: 12px; color: #64748b; font-weight: 400; margin-left: 10px; }

.matrix-scroll { overflow-x: auto; }
.matrix { border-collapse: separate; border-spacing: 4px; }
.matrix th, .matrix td { text-align: center; }
.matrix .axis-col, .matrix .axis-row {
  font-size: 12px; font-weight: 600; color: #cbd5e1;
  padding: 8px 10px; white-space: nowrap;
}
.matrix .axis-row { text-align: right; background: #222a44; border-radius: 6px; }
.matrix .axis-col { background: #222a44; border-radius: 6px; }
.corner {
  position: relative; width: 92px; height: 40px;
  background: transparent;
}
.corner-pred { position: absolute; left: 6px; bottom: 4px; font-size: 11px; color: #64748b; }
.corner-act  { position: absolute; right: 6px; top: 4px; font-size: 11px; color: #64748b; }
.cell {
  width: 56px; height: 44px;
  border-radius: 6px;
  font-size: 15px; font-weight: 600; color: #f1f5f9;
  background: #161b2e;
}
.cell--empty { color: #3b465f; }
.cell--hit { color: #ecfdf5; }
.cell--miss { color: #fef2f2; }
.total-col, .row-total {
  font-size: 12px; color: #94a3b8; font-weight: 600;
  padding: 0 8px;
}
.row-total { color: #cbd5e1; }

/* ── Empty ── */
.empty-state { text-align: center; padding: 48px 0; }
.empty-icon { font-size: 40px; color: #334155; margin-bottom: 12px; }
.empty-title { font-size: 15px; color: #cbd5e1; margin-bottom: 6px; }
.empty-desc { font-size: 13px; color: #64748b; }
</style>

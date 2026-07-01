import { createRouter, createWebHistory } from 'vue-router'
import DevicesView from '../views/DevicesView.vue'
import SessionsView from '../views/SessionsView.vue'
import ConsoleView from '../views/ConsoleView.vue'
import StreamView from '../views/StreamView.vue'
import ReplayView from '../views/ReplayView.vue'
import RecordView from '../views/RecordView.vue'
import SuitesView from '../views/SuitesView.vue'
import SuiteRunsView from '../views/SuiteRunsView.vue'
import SuiteRunDetailView from '../views/SuiteRunDetailView.vue'
import ScheduledTasksView from '../views/ScheduledTasksView.vue'
import DiagnosisEvalView from '../views/DiagnosisEvalView.vue'

export default createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/devices' },
    { path: '/devices', component: DevicesView },
    { path: '/devices/:id/stream', component: StreamView },
    { path: '/sessions', component: SessionsView },
    { path: '/console/:sessionId', component: ConsoleView },
    { path: '/replay', component: ReplayView },
    { path: '/record', component: RecordView },
    { path: '/suites', component: SuitesView },
    { path: '/suite-runs', component: SuiteRunsView },
    { path: '/suite-runs/:suiteRunId', component: SuiteRunDetailView },
    { path: '/scheduled-tasks', component: ScheduledTasksView },
    { path: '/diagnosis-eval', component: DiagnosisEvalView },
  ]
})

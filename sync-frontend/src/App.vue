<template>
  <el-container style="height: 100vh;">
    <el-aside width="180px" style="background: #1a1a2e; border-right: 1px solid #0f3460;">
      <div style="padding: 20px 16px; color: #a78bfa; font-weight: bold; font-size: 15px;">
        SyncPlatform
      </div>
      <el-menu
        :default-active="route.path"
        router
        background-color="#1a1a2e"
        text-color="#94a3b8"
        active-text-color="#a78bfa"
      >
        <el-menu-item index="/devices">设备管理</el-menu-item>
        <el-menu-item index="/sessions">会话列表</el-menu-item>
        <el-menu-item index="/record">录制脚本</el-menu-item>
        <el-menu-item index="/replay">回放脚本</el-menu-item>
        <el-menu-item index="/suites">测试集</el-menu-item>
        <el-menu-item index="/suite-runs">批次记录</el-menu-item>
        <el-menu-item index="/scheduled-tasks">定时任务</el-menu-item>
        <el-menu-item index="/diagnosis-eval">诊断评估</el-menu-item>
      </el-menu>
      <div v-if="ocrMissing" class="ocr-notice">
        OCR 服务未运行<br/>
        <span class="ocr-hint">录制/回放文字识别需安装 OCR 组件</span>
      </div>
    </el-aside>
    <el-main style="background: #0f172a; padding: 24px;">
      <router-view />
    </el-main>
  </el-container>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import http from './api/http'

const route = useRoute()
const ocrMissing = ref(false)

onMounted(async () => {
  try {
    await http.post('/ocr/scan-all', { image: '' })
  } catch (e: any) {
    // Connection refused or timeout → OCR not running
    if (e?.code === 'ECONNREFUSED' || e?.code === 'ERR_NETWORK' || e?.response?.status === 404) {
      ocrMissing.value = true
    }
  }
})
</script>

<style>
* { box-sizing: border-box; }
body { margin: 0; background: #0f172a; }
.ocr-notice {
  position: absolute;
  bottom: 12px;
  left: 10px;
  right: 10px;
  background: rgba(250, 204, 21, 0.08);
  border: 1px solid rgba(250, 204, 21, 0.2);
  border-radius: 8px;
  padding: 10px;
  font-size: 12px;
  color: #facc15;
  text-align: center;
  line-height: 1.5;
}
.ocr-hint {
  color: #94a3b8;
  font-size: 11px;
}
</style>

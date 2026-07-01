import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import fs from 'node:fs'

export default defineConfig({
  plugins: [vue()],
  server: {
    host: true,
    https: {
      cert: fs.readFileSync('./ssl/server.crt'),
      key:  fs.readFileSync('./ssl/server.key'),
    },
    hmr: {
      protocol: 'wss',
      port: 5173,
    },
    proxy: {
      '/api': 'http://localhost:8080',
      '/ws': { target: 'ws://localhost:8080', ws: true, changeOrigin: true }
    }
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['src/test/setup.ts']
  }
})

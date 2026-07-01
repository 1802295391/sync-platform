const { app, BrowserWindow, Tray, Menu, nativeImage, dialog } = require('electron')
const path = require('path')
const { spawn } = require('child_process')
const http = require('http')

let mainWindow = null
let tray = null
let javaProcess = null
let ocrProcess = null

const isDev = !app.isPackaged
const APP_DIR = isDev ? path.join(__dirname, '..') : path.dirname(app.getPath('exe'))

// ── Service management ──────────────────────────────────────────────

function getJavaPath() {
  if (process.platform === 'win32') {
    return path.join(APP_DIR, 'jre-minimal', 'bin', 'java.exe')
  }
  return path.join(APP_DIR, 'jre-minimal', 'bin', 'java')
}

function getBackendCp() {
  const classesDir = path.join(APP_DIR, 'backend', 'BOOT-INF', 'classes')
  const libDir = path.join(APP_DIR, 'backend', 'BOOT-INF', 'lib')
  const fs = require('fs')
  let cp = classesDir
  if (fs.existsSync(libDir)) {
    const jars = fs.readdirSync(libDir).filter(f => f.endsWith('.jar'))
    jars.forEach(j => { cp += path.delimiter + path.join(libDir, j) })
  }
  return cp
}

function startJavaBackend() {
  const java = getJavaPath()
  const fs = require('fs')
  if (!fs.existsSync(java)) {
    console.error('Java not found at', java)
    return
  }

  const cp = getBackendCp()
  const dbDir = path.join(app.getPath('userData'), 'data')
  fs.mkdirSync(dbDir, { recursive: true })

  javaProcess = spawn(java, [
    '-cp', cp,
    '-Dspring.datasource.url=jdbc:h2:file:' + path.join(dbDir, 'sync_platform') + ';MODE=MySQL;DB_CLOSE_DELAY=-1',
    'com.sync.api.SyncApiApplication',
    '--server.port=8080'
  ], {
    cwd: app.getPath('userData'),
    stdio: ['ignore', 'pipe', 'pipe'],
  })

  javaProcess.stdout.on('data', d => console.log('[backend]', d.toString().trim()))
  javaProcess.stderr.on('data', d => console.error('[backend]', d.toString().trim()))
  javaProcess.on('exit', code => console.log('[backend] exited with code', code))
}

function startOcrService() {
  const python = path.join(APP_DIR, 'ocr', 'python.exe')
  const fs = require('fs')
  if (!fs.existsSync(python)) return

  ocrProcess = spawn(python, [
    '-m', 'uvicorn', 'app.main:app',
    '--host', '127.0.0.1', '--port', '8000'
  ], {
    cwd: path.join(APP_DIR, 'ocr'),
    stdio: ['ignore', 'pipe', 'pipe'],
  })
  ocrProcess.stdout.on('data', d => console.log('[ocr]', d.toString().trim()))
  ocrProcess.stderr.on('data', d => console.error('[ocr]', d.toString().trim()))
}

function stopBackend() {
  if (javaProcess) { javaProcess.kill(); javaProcess = null }
  if (ocrProcess) { ocrProcess.kill(); ocrProcess = null }
}

// ── Health check ─────────────────────────────────────────────────────

function waitForBackend(url, retries = 30, interval = 1000) {
  return new Promise((resolve) => {
    let attempts = 0
    const check = () => {
      attempts++
      http.get(url, (res) => {
        res.resume()
        resolve(true)
      }).on('error', () => {
        if (attempts < retries) setTimeout(check, interval)
        else resolve(false)
      })
    }
    check()
  })
}

// ── Window ────────────────────────────────────────────────────────────

async function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1400,
    height: 900,
    minWidth: 1024,
    minHeight: 680,
    title: 'Sync Platform',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
    },
    show: false,
  })

  mainWindow.once('ready-to-show', () => mainWindow.show())

  if (isDev) {
    // In dev, load from Vite dev server
    mainWindow.loadURL('https://localhost:5173').catch(() => {
      // Fallback: load built files if Vite is not running
      const distPath = path.join(__dirname, '..', 'sync-frontend', 'dist', 'index.html')
      const fs = require('fs')
      if (fs.existsSync(distPath)) {
        mainWindow.loadFile(distPath)
      }
    })
    mainWindow.webContents.openDevTools({ mode: 'detach' })
  } else {
    mainWindow.loadFile(path.join(APP_DIR, 'frontend', 'index.html'))
  }

  mainWindow.on('close', (e) => {
    // Minimize to tray instead of closing
    if (tray && !app.isQuitting) {
      e.preventDefault()
      mainWindow.hide()
    }
  })
}

// ── Tray ─────────────────────────────────────────────────────────────

function createTray() {
  // 16x16 empty icon
  const icon = nativeImage.createEmpty()
  tray = new Tray(icon.resize({ width: 16, height: 16 }))

  const menu = Menu.buildFromTemplate([
    { label: '显示窗口', click: () => { if (mainWindow) mainWindow.show() } },
    { type: 'separator' },
    { label: '重启后端', click: () => { stopBackend(); startJavaBackend() } },
    { type: 'separator' },
    { label: '退出', click: () => { app.isQuitting = true; app.quit() } },
  ])

  tray.setToolTip('Sync Platform')
  tray.setContextMenu(menu)
  tray.on('click', () => { if (mainWindow) mainWindow.show() })
}

// ── App lifecycle ─────────────────────────────────────────────────────

app.isQuitting = false
app.commandLine.appendSwitch('ignore-certificate-errors')

app.whenReady().then(async () => {
  startJavaBackend()
  startOcrService()

  // Wait for backend before showing window
  const ready = await waitForBackend('http://localhost:8080/api/devices')
  if (!ready) {
    dialog.showErrorBox('启动失败', '后端服务未能启动，请检查日志。')
  }

  createTray()
  await createWindow()
})

app.on('window-all-closed', () => {
  // Don't quit on macOS; keep tray active
  if (process.platform !== 'darwin') {
    // Do nothing — tray keeps it alive
  }
})

app.on('before-quit', () => {
  app.isQuitting = true
  stopBackend()
})

app.on('activate', () => {
  if (mainWindow) mainWindow.show()
})

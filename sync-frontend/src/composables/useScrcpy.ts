import { ref, onUnmounted } from 'vue'

export type ScrcpyStatus = 'idle' | 'connecting' | 'streaming' | 'error'

export interface ScrcpyConfig {
  maxSize?: number  // 0 = native
  maxFps?: number
}

export function useScrcpy() {
  const status = ref<ScrcpyStatus>('idle')
  const errorMsg = ref<string | null>(null)
  const fps = ref(0)

  let ws: WebSocket | null = null
  let decoder: VideoDecoder | null = null
  let canvas: HTMLCanvasElement | null = null
  let ctx: CanvasRenderingContext2D | null = null

  // Keep raw NAL data WITH start codes so we can pass Annex B directly.
  let currentSpsRaw: Uint8Array | null = null
  let currentPpsRaw: Uint8Array | null = null
  let pendingSpsRaw: Uint8Array | null = null
  let pendingPpsRaw: Uint8Array | null = null

  let configured = false
  let waitingForIdr = true
  let timestamp = 0  // microseconds

  // ── FPS counter (rolling 2-second window) ─────────────────────────
  let frameTimestamps: number[] = []
  let fpsTimer: ReturnType<typeof setInterval> | null = null

  function startFpsCounter() {
    frameTimestamps = []
    fpsTimer = setInterval(() => {
      const now = performance.now()
      frameTimestamps = frameTimestamps.filter(t => now - t < 2000)
      fps.value = Math.round(frameTimestamps.length / 2)
    }, 500)
  }

  function stopFpsCounter() {
    if (fpsTimer) { clearInterval(fpsTimer); fpsTimer = null }
    fps.value = 0
    frameTimestamps = []
  }

  // ── NAL helpers ───────────────────────────────────────────────────

  function nalType(data: Uint8Array): number {
    let offset = 0
    if (data.length >= 4 && data[0] === 0 && data[1] === 0 && data[2] === 0 && data[3] === 1) offset = 4
    else if (data.length >= 3 && data[0] === 0 && data[1] === 0 && data[2] === 1) offset = 3
    return data.length > offset ? data[offset] & 0x1f : 0
  }

  function stripStartCode(nal: Uint8Array): Uint8Array {
    if (nal.length >= 4 && nal[0] === 0 && nal[1] === 0 && nal[2] === 0 && nal[3] === 1) return nal.subarray(4)
    if (nal.length >= 3 && nal[0] === 0 && nal[1] === 0 && nal[2] === 1) return nal.subarray(3)
    return nal
  }

  function spsEqual(a: Uint8Array, b: Uint8Array): boolean {
    if (a.length !== b.length) return false
    for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false
    return true
  }

  // Build codec string from SPS bytes WITHOUT start code.
  // e.g. SPS[1]=0x64 (High), [2]=0x00, [3]=0x33 → "avc1.640033"
  function getCodecString(spsRaw: Uint8Array): string {
    const sps = stripStartCode(spsRaw)   // sps[0]=NAL hdr, [1]=profile, [2]=constraint, [3]=level
    const hex = (b: number) => b.toString(16).padStart(2, '0')
    const codec = `avc1.${hex(sps[1])}${hex(sps[2])}${hex(sps[3])}`
    console.log(`[scrcpy] SPS bytes: ${Array.from(sps.slice(0, 8)).map(b => b.toString(16).padStart(2,'0')).join(' ')}`)
    console.log(`[scrcpy] codec string: ${codec}`)
    return codec
  }

  // Concatenate multiple Uint8Arrays into one.
  function concat(...parts: Uint8Array[]): Uint8Array {
    const total = parts.reduce((n, p) => n + p.length, 0)
    const out = new Uint8Array(total)
    let off = 0
    for (const p of parts) { out.set(p, off); off += p.length }
    return out
  }

  // ── VideoDecoder lifecycle ────────────────────────────────────────

  function createDecoder() {
    if (decoder) {
      try { decoder.close() } catch {}
      decoder = null
    }
    decoder = new VideoDecoder({
      output(frame) {
        if (canvas && ctx) {
          if (canvas.width !== frame.displayWidth || canvas.height !== frame.displayHeight) {
            canvas.width = frame.displayWidth
            canvas.height = frame.displayHeight
            console.log(`[scrcpy] canvas resized to ${frame.displayWidth}x${frame.displayHeight}`)
          }
          ctx.drawImage(frame, 0, 0)
        }
        frameTimestamps.push(performance.now())
        frame.close()
      },
      error(e) {
        console.error('[scrcpy] VideoDecoder error', e)
        configured = false
        waitingForIdr = true
      },
    })
    console.log('[scrcpy] VideoDecoder created')
  }

  function configureDecoder(spsRaw: Uint8Array) {
    if (!decoder || decoder.state === 'closed') createDecoder()

    // Annex B mode: do NOT provide description / avcC extradata.
    // Chrome's VideoDecoder accepts raw Annex B data when description is omitted.
    // This avoids the AVCC conversion entirely and the EncodingError it caused.
    const codec = getCodecString(spsRaw)
    console.log(`[scrcpy] VideoDecoder.configure (Annex B mode) codec=${codec}`)
    decoder!.configure({ codec, optimizeForLatency: true })
    configured = true
    waitingForIdr = true
  }

  // ── NAL processing ────────────────────────────────────────────────

  // Split one scrcpy packet (Annex B, may contain multiple NAL units) into
  // individual NAL units and process each.
  function feedPacket(data: Uint8Array) {
    // Find all 00 00 00 01 start codes and slice out each NAL unit.
    const starts: number[] = []
    for (let i = 0; i <= data.length - 4; i++) {
      if (data[i] === 0 && data[i+1] === 0 && data[i+2] === 0 && data[i+3] === 1) {
        starts.push(i)
        i += 3 // skip the 4 bytes (loop i++ gives +4 total)
      }
    }
    for (let s = 0; s < starts.length; s++) {
      const begin = starts[s]
      const end = s + 1 < starts.length ? starts[s + 1] : data.length
      feedNal(data.subarray(begin, end))
    }
  }

  function feedNal(data: Uint8Array) {
    const type = nalType(data)

    if (type === 7) {        // SPS
      pendingSpsRaw = data
      pendingPpsRaw = null
      return
    }
    if (type === 8) {        // PPS
      if (pendingSpsRaw) pendingPpsRaw = data
      return
    }
    if (type !== 5 && type !== 1) return   // skip SEI, AUD, etc.

    // Commit SPS+PPS when a new pair arrived before this frame.
    if (pendingSpsRaw && pendingPpsRaw) {
      const changed = !!currentSpsRaw && !spsEqual(
        stripStartCode(currentSpsRaw),
        stripStartCode(pendingSpsRaw),
      )
      currentSpsRaw = pendingSpsRaw
      currentPpsRaw = pendingPpsRaw
      pendingSpsRaw = null
      pendingPpsRaw = null
      if (!configured || changed) {
        console.log(`[scrcpy] SPS/PPS ${changed ? 'changed — reconfigure' : 'ready — configure'}`)
        configureDecoder(currentSpsRaw)
      }
    }

    if (!configured || !decoder || decoder.state !== 'configured') return

    if (waitingForIdr) {
      if (type !== 5) return
      waitingForIdr = false
      status.value = 'streaming'
      console.log('[scrcpy] first IDR — streaming')
    }

    // Annex B mode frame data:
    // IDR → SPS(annexb) + PPS(annexb) + IDR(annexb) — self-contained keyframe
    // P   → P(annexb) as-is
    let frameData: Uint8Array
    if (type === 5 && currentSpsRaw && currentPpsRaw) {
      frameData = concat(currentSpsRaw, currentPpsRaw, data)
    } else {
      frameData = data
    }

    timestamp += Math.round(1_000_000 / 15)

    try {
      decoder!.decode(new EncodedVideoChunk({
        type: type === 5 ? 'key' : 'delta',
        timestamp,
        data: frameData,
      }))
    } catch (e) {
      console.error('[scrcpy] decode() threw', e)
    }
  }

  // ── Connect / disconnect ──────────────────────────────────────────

  function connect(wsUrl: string, canvasEl: HTMLCanvasElement, config?: ScrcpyConfig) {
    if (typeof VideoDecoder === 'undefined') {
      status.value = 'error'
      errorMsg.value = '视频功能需要安全上下文，请用 localhost 或 HTTPS 访问'
      return
    }

    disconnect()
    canvas = canvasEl
    ctx = canvasEl.getContext('2d')
    status.value = 'connecting'
    errorMsg.value = null
    timestamp = 0

    // Append config as query params
    let url = wsUrl
    if (config) {
      const params: string[] = []
      if (config.maxSize !== undefined) params.push(`max_size=${config.maxSize}`)
      if (config.maxFps !== undefined) params.push(`max_fps=${config.maxFps}`)
      if (params.length > 0) url += (url.includes('?') ? '&' : '?') + params.join('&')
    }

    createDecoder()
    startFpsCounter()

    ws = new WebSocket(url)
    ws.binaryType = 'arraybuffer'

    ws.onopen = () => console.log('[scrcpy] WebSocket connected')

    ws.onmessage = (event) => {
      if (typeof event.data === 'string') {
        try {
          const msg = JSON.parse(event.data)
          if (msg.msg === 'size') console.log('[scrcpy] stream size', msg.width, 'x', msg.height)
        } catch { /* ignore */ }
      } else {
        feedPacket(new Uint8Array(event.data as ArrayBuffer))
      }
    }

    ws.onerror = () => {
      status.value = 'error'
      errorMsg.value = 'WebSocket connection failed'
    }

    ws.onclose = (e) => {
      console.log('[scrcpy] WebSocket closed', e.code, e.reason)
      if (status.value !== 'error') status.value = 'idle'
    }
  }

  function disconnect() {
    stopFpsCounter()
    if (ws) { ws.close(); ws = null }
    if (decoder) { try { decoder.close() } catch {}; decoder = null }
    canvas = null
    ctx = null
    configured = false
    waitingForIdr = true
    currentSpsRaw = null
    currentPpsRaw = null
    pendingSpsRaw = null
    pendingPpsRaw = null
    timestamp = 0
    status.value = 'idle'
  }

  function captureFrame(): string | null {
    if (!canvas || !ctx) return null
    return canvas.toDataURL('image/jpeg', 0.85).replace(/^data:[^,]+,/, '')
  }

  onUnmounted(disconnect)

  return { connect, disconnect, status, errorMsg, fps, captureFrame }
}

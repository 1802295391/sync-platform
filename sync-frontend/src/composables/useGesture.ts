import { onMounted, onUnmounted, type Ref } from 'vue'
import type { ActionMessage } from '../types'

export type GestureEvent = Omit<ActionMessage, 'sessionId' | 'ts'>

export function useGesture(
  canvasRef: Ref<HTMLCanvasElement | undefined>,
  onGesture: (event: GestureEvent) => void
) {
  let pressing = false
  let lastX = 0
  let lastY = 0
  let touchDownTime = 0

  // Throttle MOVE to display refresh rate: accumulate latest position, flush on rAF
  let pendingMove: { x: number; y: number } | null = null
  let moveRafId = 0

  const flushMove = () => {
    moveRafId = 0
    if (pendingMove && pressing) {
      onGesture({ type: 'TOUCH_MOVE', x: pendingMove.x, y: pendingMove.y })
    }
    pendingMove = null
  }

  function relativePos(clientX: number, clientY: number): { x: number; y: number } {
    const el = canvasRef.value!
    const r = el.getBoundingClientRect()
    // The canvas uses object-fit: contain, so the video content may not fill the
    // entire CSS box — letterbox bars appear on the sides or top/bottom.
    // Compute the actual content area within the CSS box using the canvas intrinsic
    // dimensions (el.width / el.height), then map click position into that area.
    const scale = Math.min(r.width / el.width, r.height / el.height)
    const contentW = el.width * scale
    const contentH = el.height * scale
    const offsetX = (r.width - contentW) / 2
    const offsetY = (r.height - contentH) / 2
    return {
      x: Math.max(0, Math.min(1, (clientX - r.left - offsetX) / contentW)),
      y: Math.max(0, Math.min(1, (clientY - r.top - offsetY) / contentH)),
    }
  }

  const mousedown = (e: MouseEvent) => {
    pressing = true
    touchDownTime = Date.now()
    const pos = relativePos(e.clientX, e.clientY)
    lastX = pos.x; lastY = pos.y
    onGesture({ type: 'TOUCH_DOWN', x: pos.x, y: pos.y })
  }

  const mousemove = (e: MouseEvent) => {
    if (!pressing) return
    const pos = relativePos(e.clientX, e.clientY)
    lastX = pos.x; lastY = pos.y
    // Overwrite pending with latest position; schedule rAF flush if not already pending
    pendingMove = pos
    if (!moveRafId) moveRafId = requestAnimationFrame(flushMove)
  }

  const mouseup = (e: MouseEvent) => {
    if (!pressing) return
    pressing = false
    // Cancel any pending MOVE — UP takes precedence
    if (moveRafId) { cancelAnimationFrame(moveRafId); moveRafId = 0 }
    pendingMove = null
    const pos = relativePos(e.clientX, e.clientY)
    lastX = pos.x; lastY = pos.y
    const holdDuration = Date.now() - touchDownTime
    onGesture({ type: 'TOUCH_UP', x: pos.x, y: pos.y, duration: holdDuration })
  }

  const mouseleave = () => {
    if (!pressing) return
    pressing = false
    if (moveRafId) { cancelAnimationFrame(moveRafId); moveRafId = 0 }
    pendingMove = null
    const holdDuration = Date.now() - touchDownTime
    onGesture({ type: 'TOUCH_UP', x: lastX, y: lastY, duration: holdDuration })
  }

  onMounted(() => {
    const el = canvasRef.value
    if (!el) return
    el.addEventListener('mousedown', mousedown)
    el.addEventListener('mousemove', mousemove)
    el.addEventListener('mouseup', mouseup)
    el.addEventListener('mouseleave', mouseleave)
  })

  onUnmounted(() => {
    const el = canvasRef.value
    if (!el) return
    el.removeEventListener('mousedown', mousedown)
    el.removeEventListener('mousemove', mousemove)
    el.removeEventListener('mouseup', mouseup)
    el.removeEventListener('mouseleave', mouseleave)
    if (moveRafId) { cancelAnimationFrame(moveRafId); moveRafId = 0 }
  })
}

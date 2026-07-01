# Long Press Gesture Support — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Record and replay long press gestures — touch held > 500 ms with < 2% screen displacement is classified as LONG_PRESS instead of a tap.

**Architecture:** `useGesture.ts` records `touchDownTime` at mousedown and passes `duration` on TOUCH_UP. `RecordView.handleGesture()` classifies tap vs long press based on that duration and displacement, dispatches `POST /api/devices/{udid}/longpress`, and saves a `LONG_PRESS` step. `ReplayService` executes `LONG_PRESS` via `adb shell input swipe x y x y duration` (same-point swipe). No DB migration needed — `duration_ms` column already exists in `replay_steps`.

**Tech Stack:** TypeScript / Vue 3 (frontend), Spring Boot / Java 21 (backend), ADB shell input swipe.

---

## File Map

| File | Change |
|------|--------|
| `sync-api/src/main/java/com/sync/api/service/AdbCommandExecutor.java` | Add `longPress()` method |
| `sync-api/src/main/java/com/sync/api/controller/DeviceController.java` | Add `POST /{udid}/longpress` endpoint + `LongPressRequest` DTO |
| `sync-api/src/main/java/com/sync/api/service/ReplayService.java` | Add `case "LONG_PRESS"` in `executeStep()`, `mapActionType()`, `buildParams()` |
| `sync-frontend/src/types/index.ts` | Add `'LONG_PRESS'` to `ReplayStepType` |
| `sync-frontend/src/api/devices.ts` | Add `longPressDevice()` |
| `sync-frontend/src/composables/useGesture.ts` | Track `touchDownTime`; pass `duration` on TOUCH_UP |
| `sync-frontend/src/views/RecordView.vue` | Import `longPressDevice`; add constants; LONG_PRESS branch in `handleGesture()`; update `describeStep()` |
| `sync-frontend/src/views/ReplayView.vue` | Update `mapActionType()` and `describeStep()` for LONG_PRESS |

---

## Task 1: Backend — AdbCommandExecutor.longPress() + DeviceController /longpress

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/AdbCommandExecutor.java`
- Modify: `sync-api/src/main/java/com/sync/api/controller/DeviceController.java`

- [ ] **Step 1: Read AdbCommandExecutor.java**

Read the file to find the `tap()` method pattern (it uses `runAdb(..., "shell", "input", "swipe", ...)` with same start/end coordinates). The new `longPress()` method will follow the same pattern.

- [ ] **Step 2: Add longPress() to AdbCommandExecutor.java**

Add this method directly after the `tap()` method:

```java
public boolean longPress(String udid, double relX, double relY,
                         int screenW, int screenH, int duration) {
    int px  = (int) (relX * screenW);
    int py  = (int) (relY * screenH);
    int dur = duration > 0 ? duration : 800;
    return runAdb(udid, "shell", "input", "swipe",
            String.valueOf(px), String.valueOf(py),
            String.valueOf(px), String.valueOf(py),
            String.valueOf(dur));
}
```

- [ ] **Step 3: Read DeviceController.java**

Read the file to find the existing `POST /{udid}/tap` endpoint and the `TapRequest` DTO as a pattern to follow.

- [ ] **Step 4: Add /longpress endpoint to DeviceController.java**

Add after the existing tap endpoint:

```java
@PostMapping("/{udid}/longpress")
public ResponseEntity<Void> longPress(
        @PathVariable String udid,
        @RequestBody LongPressRequest req) {
    Device device = deviceService.findByUdid(udid).orElse(null);
    if (device == null) return ResponseEntity.notFound().build();
    adbCommandExecutor.longPress(udid, req.getX(), req.getY(),
            device.getResolutionW(), device.getResolutionH(), req.getDuration());
    return ResponseEntity.ok().build();
}

@Data
public static class LongPressRequest {
    private double x;
    private double y;
    private int    duration;
}
```

- [ ] **Step 5: Build**

Run: `mvn compile -pl sync-api -am -q`

Expected: `BUILD SUCCESS`

- [ ] **Step 6: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/service/AdbCommandExecutor.java \
        sync-api/src/main/java/com/sync/api/controller/DeviceController.java
git commit -m "feat: add longPress() method and POST /longpress endpoint"
```

---

## Task 2: Frontend — types + devices API

**Files:**
- Modify: `sync-frontend/src/types/index.ts`
- Modify: `sync-frontend/src/api/devices.ts`

- [ ] **Step 1: Read both files**

Read `types/index.ts` (line 83 has `ReplayStepType`) and `devices.ts` (find `tapDevice` to confirm the pattern).

- [ ] **Step 2: Add LONG_PRESS to ReplayStepType**

In `types/index.ts`, line 83, change:

```ts
// Before:
export type ReplayStepType = 'TAP_TEXT' | 'TAP_IMAGE' | 'SWIPE' | 'KEY_EVENT' | 'INPUT_EVENT' | 'WAIT'

// After:
export type ReplayStepType = 'TAP_TEXT' | 'TAP_IMAGE' | 'SWIPE' | 'KEY_EVENT' | 'INPUT_EVENT' | 'WAIT' | 'LONG_PRESS'
```

Note: `ActionType` (line 28) already includes `'LONG_PRESS'` and `ActionMessage.duration` already exists — no changes needed there.

- [ ] **Step 3: Add longPressDevice() to devices.ts**

Add after `tapDevice`:

```ts
export const longPressDevice = (
  udid: string,
  x: number,
  y: number,
  duration: number,
): Promise<void> =>
  http.post(`/devices/${udid}/longpress`, { x, y, duration }).then(() => {})
```

- [ ] **Step 4: TypeScript check**

Run: `cd sync-frontend && npx tsc --noEmit`

Expected: zero errors

- [ ] **Step 5: Commit**

```bash
git add sync-frontend/src/types/index.ts sync-frontend/src/api/devices.ts
git commit -m "feat: add LONG_PRESS to ReplayStepType and longPressDevice API"
```

---

## Task 3: useGesture.ts — hold duration tracking

**Files:**
- Modify: `sync-frontend/src/composables/useGesture.ts`

`GestureEvent` is `Omit<ActionMessage, 'sessionId' | 'ts'>`. Since `ActionMessage` already has `duration?: number`, TOUCH_UP events can carry duration with no type changes needed.

- [ ] **Step 1: Read useGesture.ts**

- [ ] **Step 2: Add touchDownTime variable**

After `let lastY = 0` (line 12), add:

```ts
let touchDownTime = 0
```

- [ ] **Step 3: Record timestamp in mousedown handler**

In `mousedown`, after `pressing = true`, add:

```ts
touchDownTime = Date.now()
```

- [ ] **Step 4: Pass holdDuration in mouseup handler**

In `mouseup`, change the TOUCH_UP emit from:

```ts
onGesture({ type: 'TOUCH_UP', x: pos.x, y: pos.y })
```

to:

```ts
const holdDuration = Date.now() - touchDownTime
onGesture({ type: 'TOUCH_UP', x: pos.x, y: pos.y, duration: holdDuration })
```

- [ ] **Step 5: Pass holdDuration in mouseleave handler**

In `mouseleave`, change the TOUCH_UP emit from:

```ts
onGesture({ type: 'TOUCH_UP', x: lastX, y: lastY })
```

to:

```ts
const holdDuration = Date.now() - touchDownTime
onGesture({ type: 'TOUCH_UP', x: lastX, y: lastY, duration: holdDuration })
```

- [ ] **Step 6: TypeScript check**

Run: `cd sync-frontend && npx tsc --noEmit`

Expected: zero errors

- [ ] **Step 7: Commit**

```bash
git add sync-frontend/src/composables/useGesture.ts
git commit -m "feat: track hold duration and pass with TOUCH_UP gesture event"
```

---

## Task 4: RecordView.vue — LONG_PRESS recording and dispatch

**Files:**
- Modify: `sync-frontend/src/views/RecordView.vue`

- [ ] **Step 1: Read RecordView.vue**

Focus on the imports section (find `tapDevice, swipeDevice`), the constants section (find `SWIPE_THRESHOLD`), and `handleGesture()` (around line 328).

- [ ] **Step 2: Import longPressDevice**

Find the line importing `tapDevice, swipeDevice` from `'../api/devices'` and add `longPressDevice`:

```ts
import { tapDevice, swipeDevice, longPressDevice } from '../api/devices'
```

- [ ] **Step 3: Add threshold constants**

Find where `SWIPE_THRESHOLD` is defined (e.g., `const SWIPE_THRESHOLD = 0.02`) and add two new constants directly after it:

```ts
const LONG_PRESS_THRESHOLD_MS = 500
const LONG_PRESS_MAX_DIST     = 0.02
```

- [ ] **Step 4: Add LONG_PRESS branch in handleGesture()**

In `handleGesture()`, find the `else` branch that currently handles taps (starting at the `} else {` after the swipe check). Replace it with:

```ts
} else if ((event.duration ?? 0) >= LONG_PRESS_THRESHOLD_MS && dist < LONG_PRESS_MAX_DIST) {
    // Long press
    const tapX = event.x
    const tapY = event.y
    const dur  = event.duration!
    longPressDevice(selectedUdid.value, tapX, tapY, dur)
    if (recordMode.value) {
      maybeInsertWait()
      recordedSteps.value.push({
        type: 'LONG_PRESS', hintX: tapX, hintY: tapY, durationMs: dur,
      })
      const logIdx = stepLogs.value.length
      pushRecordLog({
        stepIdx:    logIdx,
        actionType: 'LongPress',
        params:     `(${pct(tapX)},${pct(tapY)}) ${dur}ms`,
        status:     'ok',
        durationMs: dur,
        executedAt: new Date().toLocaleTimeString(),
        beforeImg:  recordBeforeImg,
        afterImg:   '',
        source:     'record',
        _afterPending: true,
      })
      setTimeout(() => {
        const after = masterScreenRef.value?.captureFrame() ?? ''
        if (stepLogs.value[logIdx]) {
          stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
        }
      }, 600)
    }
  } else {
    // Tap — existing code unchanged
```

- [ ] **Step 5: Update describeStep() in RecordView.vue**

Find `describeStep()` and add a LONG_PRESS case before the final `return step.type`:

```ts
if (step.type === 'LONG_PRESS') return `长按 (${pct(step.hintX)}, ${pct(step.hintY)}) ${step.durationMs}ms`
```

- [ ] **Step 6: TypeScript check**

Run: `cd sync-frontend && npx tsc --noEmit`

Expected: zero errors

- [ ] **Step 7: Commit**

```bash
git add sync-frontend/src/views/RecordView.vue
git commit -m "feat: record and dispatch LONG_PRESS gestures in RecordView"
```

---

## Task 5: ReplayView.vue — LONG_PRESS in steps preview

**Files:**
- Modify: `sync-frontend/src/views/ReplayView.vue`

- [ ] **Step 1: Read ReplayView.vue**

Focus on `mapActionType()` (around line 164) and `describeStep()` (around line 172).

- [ ] **Step 2: Update mapActionType()**

Add `LONG_PRESS` to the map object:

```ts
function mapActionType(type: string): string {
  const map: Record<string, string> = {
    TAP_TEXT: 'Click', TAP_IMAGE: 'Click', SWIPE: 'Swipe',
    WAIT: 'Wait', KEY_EVENT: 'Key', INPUT_EVENT: 'Text',
    LONG_PRESS: 'LongPress',
  }
  return map[type] ?? type
}
```

- [ ] **Step 3: Update describeStep()**

Add LONG_PRESS case before `return step.type`:

```ts
if (step.type === 'LONG_PRESS')
  return `长按 (${pct(step.hintX)}, ${pct(step.hintY)}) ${step.durationMs}ms`
```

- [ ] **Step 4: TypeScript check**

Run: `cd sync-frontend && npx tsc --noEmit`

Expected: zero errors

- [ ] **Step 5: Commit**

```bash
git add sync-frontend/src/views/ReplayView.vue
git commit -m "feat: display LONG_PRESS steps in ReplayView steps preview"
```

---

## Task 6: ReplayService.java — execute LONG_PRESS during replay

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`

- [ ] **Step 1: Read ReplayService.java**

Focus on `executeStep()` (the switch statement), `mapActionType()`, and `buildParams()`.

- [ ] **Step 2: Add case "LONG_PRESS" in executeStep()**

In the switch inside `executeStep()`, add after `case "KEY_EVENT"`:

```java
case "LONG_PRESS" -> {
    int lpx = (int) (step.getHintX() * screenW);
    int lpy = (int) (step.getHintY() * screenH);
    int dur = step.getDurationMs() > 0 ? step.getDurationMs() : 800;
    runAdb(udid, "shell", "input", "swipe",
            String.valueOf(lpx), String.valueOf(lpy),
            String.valueOf(lpx), String.valueOf(lpy),
            String.valueOf(dur));
}
```

- [ ] **Step 3: Update mapActionType() for LONG_PRESS**

Add to the switch in `mapActionType()`:

```java
case "LONG_PRESS"                -> "LongPress";
```

- [ ] **Step 4: Update buildParams() for LONG_PRESS**

Add to the switch in `buildParams()`:

```java
case "LONG_PRESS" -> String.format("(%.0f%%,%.0f%%) %dms",
        step.getHintX() * 100, step.getHintY() * 100, step.getDurationMs());
```

- [ ] **Step 5: Build**

Run: `mvn compile -pl sync-api -am -q`

Expected: `BUILD SUCCESS`

- [ ] **Step 6: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/service/ReplayService.java
git commit -m "feat: execute LONG_PRESS steps during replay"
```

---

## Verification

1. Start backend: `mvn -f ~/sync-platform/sync-api/pom.xml spring-boot:run`
2. Start frontend: `cd ~/sync-platform/sync-frontend && npm run dev`
3. Open RecordView, select a device, enable record mode
4. Press and hold on the screen for > 500 ms without significant movement
5. Verify console shows no errors; recorded step list shows "长按 (X%, Y%) Nms"
6. Save as a script; open ReplayView → "查看步骤" → verify LONG_PRESS step shows "LongPress" label
7. Replay the script on the device and verify the device responds with a long press (e.g., context menu appears)

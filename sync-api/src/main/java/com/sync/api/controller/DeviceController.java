package com.sync.api.controller;

import com.sync.api.service.AdbCommandExecutor;
import com.sync.api.service.AdbDeviceScanner;
import com.sync.common.protocol.ActionMessage;
import com.sync.common.protocol.ActionType;
import com.sync.core.entity.Device;
import com.sync.core.service.DeviceService;
import com.sync.core.service.ScreenshotService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/devices")
@RequiredArgsConstructor
public class DeviceController {

    private final DeviceService       deviceService;
    private final AdbDeviceScanner    adbDeviceScanner;
    private final ScreenshotService   screenshotService;
    private final AdbCommandExecutor  adbCommandExecutor;

    @Value("${adb.path:adb}")
    private String adbPath;

    @GetMapping
    public List<Device> listOnline() {
        return deviceService.listOnlineDevices();
    }

    @GetMapping("/all")
    public List<Device> listAll() {
        return deviceService.listAllDevices();
    }

    @GetMapping("/{udid}/stream-url")
    public ResponseEntity<Map<String, String>> getStreamUrl(@PathVariable String udid) {
        String url = deviceService.getStreamUrl(udid);
        if (url == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(Map.of("streamUrl", url));
    }

    @GetMapping("/{id}/stream-info")
    public ResponseEntity<DeviceService.StreamInfo> getStreamInfo(@PathVariable Long id) {
        return deviceService.getStreamInfo(id)
            .map(ResponseEntity::ok)
            .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/sync")
    public ResponseEntity<Map<String, Integer>> syncAdbDevices() {
        int count = adbDeviceScanner.scan();
        return ResponseEntity.ok(Map.of("synced", count));
    }

    @GetMapping("/{udid}/screenshot")
    public ResponseEntity<Map<String, String>> screenshot(@PathVariable String udid) {
        try {
            String base64 = screenshotService.getBase64Png(udid);
            return ResponseEntity.ok(Map.of("image", base64));
        } catch (Exception e) {
            log.warn("[SCREENSHOT] failed for {}: {}", udid, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/{udid}/tap")
    public ResponseEntity<Void> tap(@PathVariable String udid, @RequestBody TapRequest req) {
        Device device = deviceService.findByUdid(udid).orElse(null);
        if (device == null) return ResponseEntity.notFound().build();
        adbCommandExecutor.tap(udid, req.getX(), req.getY(),
                device.getResolutionW(), device.getResolutionH());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{udid}/longpress")
    public ResponseEntity<Void> longPress(@PathVariable String udid, @RequestBody LongPressRequest req) {
        Device device = deviceService.findByUdid(udid).orElse(null);
        if (device == null) return ResponseEntity.notFound().build();
        adbCommandExecutor.longPress(udid, req.getX(), req.getY(),
                device.getResolutionW(), device.getResolutionH(), req.getDuration());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{udid}/swipe")
    public ResponseEntity<Void> swipe(@PathVariable String udid, @RequestBody SwipeRequest req) {
        Device device = deviceService.findByUdid(udid).orElse(null);
        if (device == null) return ResponseEntity.notFound().build();
        int w = device.getResolutionW(), h = device.getResolutionH();
        int x1 = (int)(req.getX()  * w), y1 = (int)(req.getY()  * h);
        int x2 = (int)(req.getX2() * w), y2 = (int)(req.getY2() * h);
        int dur = req.getDuration() > 0 ? req.getDuration() : 300;
        try {
            new ProcessBuilder(adbPath, "-s", udid, "shell", "input", "swipe",
                String.valueOf(x1), String.valueOf(y1),
                String.valueOf(x2), String.valueOf(y2),
                String.valueOf(dur)).start().waitFor();
        } catch (Exception e) {
            log.warn("[SWIPE] REST failed for {}: {}", udid, e.getMessage());
        }
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{udid}/input-text")
    public ResponseEntity<Void> inputText(@PathVariable String udid, @RequestBody InputTextRequest req) {
        Device device = deviceService.findByUdid(udid).orElse(null);
        if (device == null) return ResponseEntity.notFound().build();
        ActionMessage action = new ActionMessage();
        action.setType(ActionType.INPUT_EVENT);
        action.setText(req.getText());
        adbCommandExecutor.execute(udid, action, device.getResolutionW(), device.getResolutionH());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{udid}/keyevent")
    public ResponseEntity<Void> keyEvent(@PathVariable String udid, @RequestBody KeyEventRequest req) {
        Device device = deviceService.findByUdid(udid).orElse(null);
        if (device == null) return ResponseEntity.notFound().build();
        ActionMessage action = new ActionMessage();
        action.setType(ActionType.KEY_EVENT);
        action.setKeyCode(req.getKeyCode());
        adbCommandExecutor.execute(udid, action, device.getResolutionW(), device.getResolutionH());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{udid}/touch-event")
    public ResponseEntity<Void> touchEvent(@PathVariable String udid, @RequestBody TouchEventRequest req) {
        Device device = deviceService.findByUdid(udid).orElse(null);
        if (device == null) return ResponseEntity.notFound().build();
        ActionMessage action = new ActionMessage();
        action.setType(ActionType.valueOf(req.getType()));
        action.setX(req.getX());
        action.setY(req.getY());
        action.setDuration(req.getDuration());
        adbCommandExecutor.execute(udid, action, device.getResolutionW(), device.getResolutionH());
        return ResponseEntity.ok().build();
    }

    @Data
    public static class TouchEventRequest {
        private String type;  // TOUCH_DOWN, TOUCH_MOVE, TOUCH_UP
        private double x;
        private double y;
        private int    duration;  // ms; passed for long-press UP so fallback uses correct hold time
    }

    @Data
    public static class InputTextRequest {
        private String text;
    }

    @Data
    public static class KeyEventRequest {
        private int keyCode;
    }

    @Data
    public static class TapRequest {
        private double x;
        private double y;
    }

    @Data
    public static class LongPressRequest {
        private double x;
        private double y;
        private int    duration;
    }

    @Data
    public static class SwipeRequest {
        private double x;
        private double y;
        private double x2;
        private double y2;
        private int    duration;
    }
}

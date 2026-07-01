package com.sync.core.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Base64;

/**
 * Takes a screenshot from an Android device via {@code adb exec-out screencap -p}
 * and returns the PNG bytes as a Base64-encoded string.
 */
@Slf4j
@Service
public class ScreenshotService {

    @Value("${adb.path:adb}")
    private String adbPath;

    /**
     * Captures a screenshot from the specified device.
     *
     * @param udid device serial number (as shown by {@code adb devices})
     * @return Base64-encoded PNG
     * @throws Exception if the adb command fails or returns no data
     */
    public String getBase64Png(String udid) throws Exception {
        Process p = new ProcessBuilder(adbPath, "-s", udid, "exec-out", "screencap", "-p")
                .redirectErrorStream(false)
                .start();
        byte[] png = p.getInputStream().readAllBytes();
        int exit = p.waitFor();
        if (exit != 0 || png.length == 0) {
            throw new RuntimeException("screencap failed for " + udid + " exit=" + exit);
        }
        log.info("[SCREENSHOT] udid={} size={}B", udid, png.length);
        return Base64.getEncoder().encodeToString(png);
    }
}

package com.sync.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.core.entity.ReplayStep;
import com.sync.core.repository.ReplayRoundRepository;
import com.sync.core.repository.ReplayRunRepository;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ReplayStepLogRepository;
import com.sync.core.repository.ReplayStepRepository;
import com.sync.core.service.DeviceService;
import com.sync.core.service.OcrProxyService;
import com.sync.core.service.ScreenshotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReplayServiceTapRetryTest {

    @Mock ReplayScriptRepository scriptRepo;
    @Mock ReplayStepRepository   stepRepo;
    @Mock ReplayRunRepository    runRepo;
    @Mock ReplayRoundRepository  roundRepo;
    @Mock ReplayStepLogRepository stepLogRepo;
    @Mock AdbCommandExecutor     adb;
    @Mock OcrProxyService        ocr;
    @Mock ScreenshotService      screenshot;
    @Mock DeviceService          deviceService;
    @Mock ReplayStepLogService   stepLogService;
    @Mock ImageTempStore         imageTempStore;
    @Mock DiagnosisService       diagnosisService;
    @Mock VlmLocator             vlmLocator;

    ReplayService service;
    final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = new ReplayService(scriptRepo, stepRepo, runRepo, roundRepo, stepLogRepo, adb, ocr, screenshot,
                deviceService, stepLogService, imageTempStore, objectMapper, diagnosisService, vlmLocator);
        lenient().when(vlmLocator.locate(any())).thenReturn(
                new VlmLocator.LocateDecision(false, java.util.Optional.empty(), "DISABLED"));
    }

    // ── TAP_TEXT success ───────────────────────────────────────────────────

    @Test
    void executeStep_tapText_tapsFoundCoordinates() throws Exception {
        ReplayStep step = tapStep("确认", 0.5, 0.5);
        when(ocr.clickByText(eq("pre"), eq("确认"), eq(0.5), eq(0.5), any()))
                .thenReturn(OcrProxyService.OcrClickResult.found(0.6, 0.4));

        service.executeStep(step, "udid1", 1080, 1920, "pre", new java.util.ArrayList<>());

        verify(adb).tap("udid1", 0.6, 0.4, 1080, 1920);
        // no screenshot.getBase64Png called — reused preCapture
        verify(screenshot, never()).getBase64Png(any());
    }

    // ── TAP_TEXT retry then succeed ────────────────────────────────────────

    @Test
    void executeStep_tapText_retriesAndSucceedsOnSecondAttempt() throws Exception {
        ReplayStep step = tapStep("确认", 0.5, 0.5);
        when(screenshot.getBase64Png("udid1")).thenReturn("fresh");
        when(ocr.clickByText(any(), eq("确认"), eq(0.5), eq(0.5), any()))
                .thenReturn(OcrProxyService.OcrClickResult.notFound())   // attempt 1 (preCapture="")
                .thenReturn(OcrProxyService.OcrClickResult.found(0.3, 0.7)); // attempt 2

        service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>());

        verify(adb).tap("udid1", 0.3, 0.7, 1080, 1920);
        verify(ocr, times(2)).clickByText(any(), eq("确认"), eq(0.5), eq(0.5), any());
    }

    // ── TAP_TEXT 3 failures → exception ───────────────────────────────────

    @Test
    void executeStep_tapText_throwsAfterThreeFailures() throws Exception {
        ReplayStep step = tapStep("不存在", 0.5, 0.5);
        when(screenshot.getBase64Png("udid1")).thenReturn("fresh");
        when(ocr.clickByText(any(), eq("不存在"), eq(0.5), eq(0.5), any()))
                .thenReturn(OcrProxyService.OcrClickResult.notFound());

        OcrTextNotFoundException ex = assertThrows(OcrTextNotFoundException.class,
                () -> service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>()));

        assertTrue(ex.getMessage().contains("不存在"));
        assertTrue(ex.getMessage().contains("3"));
        verify(ocr, times(3)).clickByText(any(), eq("不存在"), eq(0.5), eq(0.5), any());
        verify(vlmLocator).locate(any());
        verify(adb, never()).tap(any(), anyDouble(), anyDouble(), anyInt(), anyInt());
    }

    // ── no coordinate fallback ─────────────────────────────────────────────

    @Test
    void executeStep_tapText_doesNotFallBackToHintCoords() throws Exception {
        // Verify that when OCR fails, hint coords are NOT tapped (throws instead)
        ReplayStep step = tapStep("不存在", 0.1, 0.9);
        when(screenshot.getBase64Png("udid1")).thenReturn("fresh");
        when(ocr.clickByText(any(), any(), anyDouble(), anyDouble(), any()))
                .thenReturn(OcrProxyService.OcrClickResult.notFound());

        assertThrows(OcrTextNotFoundException.class,
                () -> service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>()));

        verify(adb, never()).tap(any(), anyDouble(), anyDouble(), anyInt(), anyInt());
    }

    // ── helper ─────────────────────────────────────────────────────────────

    private ReplayStep tapStep(String text, double hintX, double hintY) {
        ReplayStep s = new ReplayStep();
        s.setType("TAP_TEXT");
        s.setTextTarget(text);
        s.setHintX(hintX);
        s.setHintY(hintY);
        return s;
    }
}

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

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReplayServiceAssertTest {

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
    }

    @Test
    void executeStep_assert_passWhenAllTextsPresent() throws Exception {
        ReplayStep step = assertStep("[\"支付成功\",\"返回首页\"]");
        when(screenshot.getBase64Png("udid1")).thenReturn("b64");
        when(ocr.scanAll("b64")).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("支付成功", 0.5, 0.3),
                new OcrProxyService.ScanAllItem("返回首页", 0.5, 0.8)
        ));
        assertDoesNotThrow(() -> service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>()));
    }

    @Test
    void executeStep_assert_throwsWhenTextMissing() throws Exception {
        ReplayStep step = assertStep("[\"支付成功\",\"未知文字\"]");
        when(screenshot.getBase64Png("udid1")).thenReturn("b64");
        when(ocr.scanAll("b64")).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("支付成功", 0.5, 0.3)
        ));
        AssertionFailedException ex = assertThrows(AssertionFailedException.class,
                () -> service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>()));
        assertTrue(ex.getMessage().contains("未知文字"));
    }

    @Test
    void executeStep_assert_partialContainMatch() throws Exception {
        // "确认" should match OCR text "确认下单"
        ReplayStep step = assertStep("[\"确认\"]");
        when(screenshot.getBase64Png("udid1")).thenReturn("b64");
        when(ocr.scanAll("b64")).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("确认下单", 0.5, 0.5)
        ));
        assertDoesNotThrow(() -> service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>()));
    }

    @Test
    void executeStep_assert_throwsWhenAssertTextsNull() {
        ReplayStep step = new ReplayStep();
        step.setType("ASSERT");
        step.setHintX(0); step.setHintY(0);
        step.setAssertTexts(null);
        assertThrows(IllegalArgumentException.class,
                () -> service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>()));
    }

    @Test
    void executeStep_assert_throwsWhenAssertTextsInvalidJson() {
        ReplayStep step = new ReplayStep();
        step.setType("ASSERT");
        step.setHintX(0); step.setHintY(0);
        step.setAssertTexts("not valid json");
        assertThrows(IllegalArgumentException.class,
                () -> service.executeStep(step, "udid1", 1080, 1920, "", new java.util.ArrayList<>()));
    }

    private ReplayStep assertStep(String assertTextsJson) {
        ReplayStep s = new ReplayStep();
        s.setType("ASSERT");
        s.setHintX(0); s.setHintY(0);
        s.setAssertTexts(assertTextsJson);
        return s;
    }
}

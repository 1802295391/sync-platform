package com.sync.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.core.entity.ReplayStep;
import com.sync.core.repository.*;
import com.sync.core.service.DeviceService;
import com.sync.core.service.OcrProxyService;
import com.sync.core.service.ScreenshotService;
import com.sync.core.vlm.VlmLocateRequest;
import com.sync.core.vlm.VlmLocateResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReplayServiceVlmFallbackTest {
    @Mock ReplayScriptRepository scriptRepo;
    @Mock ReplayStepRepository stepRepo;
    @Mock ReplayRunRepository runRepo;
    @Mock ReplayRoundRepository roundRepo;
    @Mock ReplayStepLogRepository stepLogRepo;
    @Mock AdbCommandExecutor adb;
    @Mock OcrProxyService ocr;
    @Mock ScreenshotService screenshot;
    @Mock DeviceService deviceService;
    @Mock ReplayStepLogService stepLogService;
    @Mock ImageTempStore imageTempStore;
    @Mock DiagnosisService diagnosisService;
    @Mock VlmLocator vlmLocator;

    private ReplayService service;

    @BeforeEach
    void setUp() {
        service = new ReplayService(scriptRepo, stepRepo, runRepo, roundRepo, stepLogRepo, adb, ocr, screenshot,
                deviceService, stepLogService, imageTempStore, new ObjectMapper(), diagnosisService, vlmLocator);
    }

    @Test
    void everyConstructorRequiresVlmLocator() {
        assertTrue(Arrays.stream(ReplayService.class.getDeclaredConstructors())
                .allMatch(constructor -> Arrays.asList(constructor.getParameterTypes()).contains(VlmLocator.class)));
    }

    @Test
    void ocrSuccessOnAnyAttemptNeverInvokesVlm() throws Exception {
        for (int successAttempt = 1; successAttempt <= 3; successAttempt++) {
            reset(ocr, screenshot, adb, vlmLocator);
            when(screenshot.getBase64Png("device")).thenReturn("shot-1", "shot-2", "shot-3");
            OcrProxyService.OcrClickResult[] results = new OcrProxyService.OcrClickResult[successAttempt];
            for (int i = 0; i < successAttempt - 1; i++) results[i] = OcrProxyService.OcrClickResult.notFound();
            results[successAttempt - 1] = OcrProxyService.OcrClickResult.found(.25, .75);
            when(ocr.clickByText(anyString(), eq("Confirm"), eq(.4), eq(.6), any()))
                    .thenReturn(results[0], java.util.Arrays.copyOfRange(results, 1, results.length));

            service.executeStep(tapStep(), "device", 1000, 2000, "", new ArrayList<>());

            verify(ocr, times(successAttempt)).clickByText(anyString(), eq("Confirm"), eq(.4), eq(.6), any());
            verifyNoInteractions(vlmLocator);
            verify(adb).tap("device", .25, .75, 1000, 2000);
        }
    }

    @Test
    void acceptedVlmAfterThreeOcrFailuresClicksNormalizedCoordinatesAndBuildsRequest() throws Exception {
        String screenshotPayload = "SECRET_BASE64_SCREENSHOT";
        when(screenshot.getBase64Png("device")).thenReturn(screenshotPayload);
        when(ocr.clickByText(anyString(), eq("Confirm"), anyDouble(), anyDouble(), any()))
                .thenReturn(OcrProxyService.OcrClickResult.notFound());
        VlmLocateResult result = new VlmLocateResult(true, "Confirm",
                new VlmLocateRequest.BoundingBox(.6, .3, .8, .5),
                new VlmLocateRequest.Point(.7, .4), .93, "MODEL_MATCH", "mock-provider");
        when(vlmLocator.locate(any())).thenReturn(
                new VlmLocator.LocateDecision(true, java.util.Optional.of(result), "ACCEPTED"));
        List<String> debug = new ArrayList<>();

        double[] coordinates = service.executeStep(tapStep(), "device", 1000, 2000, "", debug);

        assertArrayEquals(new double[]{.7, .4}, coordinates);
        verify(ocr, times(3)).clickByText(anyString(), eq("Confirm"), anyDouble(), anyDouble(), any());
        verify(vlmLocator, times(1)).locate(any());
        verify(adb).tap("device", .7, .4, 1000, 2000);
        ArgumentCaptor<VlmLocateRequest> captor = ArgumentCaptor.forClass(VlmLocateRequest.class);
        verify(vlmLocator).locate(captor.capture());
        VlmLocateRequest request = captor.getValue();
        assertEquals("TAP_TEXT", request.actionType());
        assertEquals("Confirm", request.targetText());
        assertEquals("点击文字为「Confirm」的可交互控件", request.instruction());
        assertEquals(screenshotPayload, request.screenshotBase64());
        assertEquals(new VlmLocateRequest.ScreenInfo(1000, 2000), request.screen());
        assertEquals(new VlmLocateRequest.Point(.4, .6), request.recordedHint());
        assertEquals(List.of(), request.ocrCandidates());
        assertNull(request.stepContext());
        assertNull(request.pageKnowledge());
        String joinedDebug = String.join("\n", debug);
        assertTrue(joinedDebug.contains("mock-provider"));
        assertTrue(joinedDebug.contains("0.930"));
        assertTrue(joinedDebug.contains("ACCEPTED"));
        assertFalse(joinedDebug.contains(screenshotPayload));
    }

    @Test
    void rejectedVlmDecisionsDoNotClickAndPreserveOcrFailure() throws Exception {
        for (String reason : List.of("DISABLED", "LOW_CONFIDENCE", "PROVIDER_ERROR")) {
            reset(ocr, screenshot, adb, vlmLocator);
            when(screenshot.getBase64Png("device")).thenReturn("SECRET_" + reason);
            when(ocr.clickByText(anyString(), eq("Confirm"), anyDouble(), anyDouble(), any()))
                    .thenReturn(OcrProxyService.OcrClickResult.notFound());
            when(vlmLocator.locate(any())).thenReturn(
                    new VlmLocator.LocateDecision(false, java.util.Optional.empty(), reason));
            List<String> debug = new ArrayList<>();

            OcrTextNotFoundException exception = assertThrows(OcrTextNotFoundException.class,
                    () -> service.executeStep(tapStep(), "device", 1000, 2000, "", debug));

            assertEquals("文字 \"Confirm\" 未找到，已重试 3 次", exception.getMessage());
            verify(vlmLocator, times(1)).locate(any());
            verify(adb, never()).tap(anyString(), anyDouble(), anyDouble(), anyInt(), anyInt());
            assertTrue(String.join("\n", debug).contains(reason));
            assertFalse(String.join("\n", debug).contains("SECRET_" + reason));
        }
    }

    @Test
    void rejectedVlmCandidateLogsSafeMetadataButNeverScreenshot() throws Exception {
        String screenshotPayload = "SECRET_BASE64_SCREENSHOT";
        when(screenshot.getBase64Png("device")).thenReturn(screenshotPayload);
        when(ocr.clickByText(anyString(), eq("Confirm"), anyDouble(), anyDouble(), any()))
                .thenReturn(OcrProxyService.OcrClickResult.notFound());
        VlmLocateResult rejected = new VlmLocateResult(true, "Confirm",
                new VlmLocateRequest.BoundingBox(.4, .4, .6, .6),
                new VlmLocateRequest.Point(.5, .5), .42, "MODEL_MATCH", "safe-provider");
        when(vlmLocator.locate(any())).thenReturn(
                new VlmLocator.LocateDecision(false, java.util.Optional.of(rejected), "LOW_CONFIDENCE"));
        List<String> debug = new ArrayList<>();

        assertThrows(OcrTextNotFoundException.class,
                () -> service.executeStep(tapStep(), "device", 1000, 2000, "", debug));

        String joined = String.join("\n", debug);
        assertTrue(joined.contains("LOW_CONFIDENCE"));
        assertTrue(joined.contains("safe-provider"));
        assertTrue(joined.contains("0.420"));
        assertTrue(joined.contains("bbox=(0.400, 0.400, 0.600, 0.600)"));
        assertTrue(joined.contains("click=(0.500, 0.500)"));
        assertFalse(joined.contains(screenshotPayload));
        verify(adb, never()).tap(anyString(), anyDouble(), anyDouble(), anyInt(), anyInt());
    }

    private ReplayStep tapStep() {
        ReplayStep step = new ReplayStep();
        step.setType("TAP_TEXT");
        step.setTextTarget("Confirm");
        step.setHintX(.4);
        step.setHintY(.6);
        return step;
    }
}

package com.sync.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.api.controller.ReplayController.CreateScriptRequest;
import com.sync.core.entity.ReplayScript;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReplayServiceUpdateTest {

    @Mock ReplayScriptRepository  scriptRepo;
    @Mock ReplayStepRepository    stepRepo;
    @Mock ReplayRunRepository     runRepo;
    @Mock ReplayRoundRepository   roundRepo;
    @Mock ReplayStepLogRepository stepLogRepo;
    @Mock AdbCommandExecutor      adb;
    @Mock OcrProxyService         ocr;
    @Mock ScreenshotService       screenshot;
    @Mock DeviceService           deviceService;
    @Mock ReplayStepLogService    stepLogService;
    @Mock ImageTempStore          imageTempStore;
    @Mock DiagnosisService        diagnosisService;
    @Mock VlmLocator              vlmLocator;

    ReplayService service;
    final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = new ReplayService(scriptRepo, stepRepo, runRepo, roundRepo, stepLogRepo, adb, ocr, screenshot,
                deviceService, stepLogService, imageTempStore, objectMapper, diagnosisService, vlmLocator);
        lenient().when(scriptRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private ReplayScript existingScript() {
        ReplayScript s = new ReplayScript();
        s.setId(1L);
        s.setName("旧名");
        s.setDeviceUdid("udidA");
        return s;
    }

    private ReplayStep existingStep(long id, int order, String type) {
        ReplayStep s = new ReplayStep();
        s.setId(id);
        s.setScriptId(1L);
        s.setStepOrder(order);
        s.setType(type);
        return s;
    }

    private CreateScriptRequest.StepDto dto(Long id, String type) {
        CreateScriptRequest.StepDto d = new CreateScriptRequest.StepDto();
        d.setId(id);
        d.setType(type);
        return d;
    }

    @Test
    void updateScript_preservesImageTplById() {
        ReplayStep img = existingStep(10L, 0, "TAP_IMAGE");
        img.setImageTpl("OLD_B64");
        when(scriptRepo.findById(1L)).thenReturn(Optional.of(existingScript()));
        when(stepRepo.findByScriptIdOrderByStepOrder(1L)).thenReturn(List.of(img));

        CreateScriptRequest req = new CreateScriptRequest();
        req.setName("旧名");
        req.setDeviceUdid("udidA");
        // 前端不回传 imageTpl(被查询 DTO 剔除),只带 id
        req.setSteps(List.of(dto(10L, "TAP_IMAGE")));

        service.updateScript(1L, req);

        ArgumentCaptor<ReplayStep> cap = ArgumentCaptor.forClass(ReplayStep.class);
        verify(stepRepo).save(cap.capture());
        assertEquals("OLD_B64", cap.getValue().getImageTpl());
    }

    @Test
    void updateScript_deletesOmittedStepsAndRenumbers() {
        when(scriptRepo.findById(1L)).thenReturn(Optional.of(existingScript()));
        when(stepRepo.findByScriptIdOrderByStepOrder(1L)).thenReturn(List.of(
                existingStep(10L, 0, "TAP_TEXT"),
                existingStep(11L, 1, "WAIT"),
                existingStep(12L, 2, "TAP_TEXT")));

        CreateScriptRequest req = new CreateScriptRequest();
        req.setName("旧名");
        req.setDeviceUdid("udidA");
        // 删掉中间那步,只保留 10 和 12
        req.setSteps(List.of(dto(10L, "TAP_TEXT"), dto(12L, "TAP_TEXT")));

        service.updateScript(1L, req);

        verify(stepRepo).deleteByScriptId(1L);
        ArgumentCaptor<ReplayStep> cap = ArgumentCaptor.forClass(ReplayStep.class);
        verify(stepRepo, times(2)).save(cap.capture());
        List<ReplayStep> saved = cap.getAllValues();
        assertEquals(0, saved.get(0).getStepOrder());
        assertEquals(1, saved.get(1).getStepOrder());
    }

    @Test
    void updateScript_editsFieldsAndName() {
        when(scriptRepo.findById(1L)).thenReturn(Optional.of(existingScript()));
        when(stepRepo.findByScriptIdOrderByStepOrder(1L)).thenReturn(List.of(existingStep(10L, 0, "TAP_TEXT")));

        CreateScriptRequest.StepDto edited = dto(10L, "TAP_TEXT");
        edited.setTextTarget("新目标");
        CreateScriptRequest req = new CreateScriptRequest();
        req.setName("新名");
        req.setDeviceUdid("udidA");
        req.setSteps(List.of(edited));

        ReplayScript result = service.updateScript(1L, req);

        assertEquals("新名", result.getName());
        ArgumentCaptor<ReplayStep> cap = ArgumentCaptor.forClass(ReplayStep.class);
        verify(stepRepo).save(cap.capture());
        assertEquals("新目标", cap.getValue().getTextTarget());
    }

    @Test
    void updateScript_throwsWhenScriptMissing() {
        when(scriptRepo.findById(99L)).thenReturn(Optional.empty());
        CreateScriptRequest req = new CreateScriptRequest();
        req.setSteps(List.of());
        assertThrows(NoSuchElementException.class, () -> service.updateScript(99L, req));
    }
}

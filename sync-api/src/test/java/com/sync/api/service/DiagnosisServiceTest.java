package com.sync.api.service;

import com.sync.core.diagnosis.Bucket;
import com.sync.core.diagnosis.DiagnosisCategory;
import com.sync.core.diagnosis.DiagnosisProvider;
import com.sync.core.diagnosis.DiagnosisResult;
import com.sync.core.diagnosis.FailureContext;
import com.sync.core.entity.ReplayStep;
import com.sync.core.service.OcrProxyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DiagnosisServiceTest {

    @Mock OcrProxyService    ocr;
    @Mock DiagnosisProvider  provider;
    @InjectMocks DiagnosisService service;

    private ReplayStep step(String type, String target) {
        ReplayStep s = new ReplayStep();
        s.setType(type);
        s.setTextTarget(target);
        return s;
    }

    @Test
    void assemblesContextAndReturnsProviderResult() {
        when(ocr.scanAll(anyString())).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("网络异常", 0.5, 0.5)));
        when(provider.diagnose(any(FailureContext.class))).thenReturn(
                DiagnosisResult.of(DiagnosisCategory.NETWORK_ERROR, 0.85, "x", "y"));

        DiagnosisResult r = service.diagnose(
                "FAKEBASE64",
                step("TAP_TEXT", "立即下单"),
                new OcrTextNotFoundException("文字 \"立即下单\" 未找到,已重试 3 次"),
                List.of("打开 App", "登录"));

        assertThat(r).isNotNull();
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.NETWORK_ERROR);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
    }

    @Test
    void returnsNullWhenProviderThrows() {
        when(ocr.scanAll(anyString())).thenReturn(List.of());
        when(provider.diagnose(any(FailureContext.class)))
                .thenThrow(new RuntimeException("provider boom"));

        DiagnosisResult r = service.diagnose(
                "FAKEBASE64", step("TAP_TEXT", "x"),
                new RuntimeException("step fail"), List.of());

        assertThat(r).isNull();
    }

    @Test
    void returnsNullWhenFailureImageBlank() {
        DiagnosisResult r = service.diagnose(
                "", step("TAP_TEXT", "x"),
                new RuntimeException("step fail"), List.of());
        assertThat(r).isNull();
    }
}

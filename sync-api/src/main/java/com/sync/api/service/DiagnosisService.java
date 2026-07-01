package com.sync.api.service;

import com.sync.core.diagnosis.DiagnosisProvider;
import com.sync.core.diagnosis.DiagnosisResult;
import com.sync.core.diagnosis.FailureContext;
import com.sync.core.entity.ReplayStep;
import com.sync.core.service.OcrProxyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 旁路失败诊断:在回放失败 catch 块调用,组装上下文并调 provider。
 * 设计为永不抛异常 —— 任何失败返回 null,回放主流程不受影响。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DiagnosisService {

    private final OcrProxyService   ocr;
    private final DiagnosisProvider provider;

    /**
     * @param failureImgBase64 已生成的失败现场截图(base64,可能为空)
     * @param step             失败的步骤
     * @param ex               导致失败的异常
     * @param priorStepDescs   前序步骤描述(用于上下文)
     * @return 诊断结果;无法诊断或出错时返回 null
     */
    public DiagnosisResult diagnose(String failureImgBase64, ReplayStep step,
                                    Throwable ex, List<String> priorStepDescs) {
        if (failureImgBase64 == null || failureImgBase64.isBlank()) {
            return null;
        }
        try {
            List<OcrProxyService.ScanAllItem> items = ocr.scanAll(failureImgBase64);
            List<String> ocrTexts = items.stream()
                    .map(OcrProxyService.ScanAllItem::getText)
                    .toList();

            FailureContext ctx = FailureContext.builder()
                    .actionType(step.getType())
                    .targetText(step.getTextTarget())
                    .exceptionType(ex != null ? ex.getClass().getSimpleName() : "")
                    .exceptionMessage(ex != null ? ex.getMessage() : "")
                    .ocrTexts(ocrTexts)
                    .priorStepDescs(priorStepDescs != null ? priorStepDescs : List.of())
                    .failureImgBase64(failureImgBase64)
                    .build();

            DiagnosisResult result = provider.diagnose(ctx);
            log.info("[Diagnosis] step type={} target='{}' → category={} confidence={}",
                    step.getType(), step.getTextTarget(),
                    result != null ? result.getCategory() : null,
                    result != null ? result.getConfidence() : null);
            return result;
        } catch (Exception e) {
            log.warn("[Diagnosis] failed, skip: {}", e.getMessage());
            return null;
        }
    }
}

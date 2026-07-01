package com.sync.core.diagnosis;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 一次步骤失败的全部证据,喂给 DiagnosisProvider。
 * failureImgBase64 当前规则实现不用,保留给后续多模态 provider。
 */
@Data
@Builder
public class FailureContext {
    private final String       actionType;        // TAP_TEXT | ASSERT | ...(ReplayStep.type)
    private final String       targetText;        // 期望点击/断言的文字,可能为 null
    private final String       exceptionType;     // 异常 simpleName,如 OcrTextNotFoundException
    private final String       exceptionMessage;  // 异常 message
    private final List<String> ocrTexts;          // 失败现场整屏 OCR 文字
    private final List<String> priorStepDescs;    // 前序若干步骤描述
    private final String       failureImgBase64;  // 失败现场截图,可能为空
}

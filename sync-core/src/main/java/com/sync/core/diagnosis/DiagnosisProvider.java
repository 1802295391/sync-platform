package com.sync.core.diagnosis;

public interface DiagnosisProvider {
    /** 永不抛异常:实现内部兜底,无法判断时返回 UNKNOWN 结果。 */
    DiagnosisResult diagnose(FailureContext ctx);
}

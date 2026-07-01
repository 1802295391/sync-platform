package com.sync.core.diagnosis;

import lombok.Data;

@Data
public class DiagnosisResult {
    private final DiagnosisCategory category;
    private final Bucket            bucket;
    private final double            confidence;
    private final String            explanation;
    private final String            suggestion;

    public static DiagnosisResult of(DiagnosisCategory category, double confidence,
                                     String explanation, String suggestion) {
        return new DiagnosisResult(category, category.bucket(), confidence,
                explanation, suggestion);
    }

    /** 置信度低于阈值时降级为 UNKNOWN,保留原置信度与解释,便于审计。 */
    public DiagnosisResult normalized(double threshold) {
        if (confidence < threshold && category != DiagnosisCategory.UNKNOWN) {
            return new DiagnosisResult(DiagnosisCategory.UNKNOWN, Bucket.UNKNOWN,
                    confidence, explanation, suggestion);
        }
        return this;
    }
}

package com.sync.core.diagnosis;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class DiagnosisResultTest {

    @Test
    void categoryMapsToCorrectBucket() {
        assertThat(DiagnosisCategory.NETWORK_ERROR.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.POPUP_INTERCEPT.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.APP_CRASH.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.WRONG_PAGE.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.TARGET_MISSING.bucket()).isEqualTo(Bucket.REAL);
        assertThat(DiagnosisCategory.ASSERTION_MISMATCH.bucket()).isEqualTo(Bucket.REAL);
        assertThat(DiagnosisCategory.UNKNOWN.bucket()).isEqualTo(Bucket.UNKNOWN);
    }

    @Test
    void belowThresholdResultIsDowngradedToUnknown() {
        DiagnosisResult r = DiagnosisResult.of(
                DiagnosisCategory.TARGET_MISSING, 0.4, "弱证据", "建议人工确认");
        DiagnosisResult n = r.normalized(0.5);
        assertThat(n.getCategory()).isEqualTo(DiagnosisCategory.UNKNOWN);
        assertThat(n.getBucket()).isEqualTo(Bucket.UNKNOWN);
        assertThat(n.getConfidence()).isEqualTo(0.4);
        assertThat(n.getExplanation()).isEqualTo("弱证据");
    }

    @Test
    void aboveThresholdResultIsUnchanged() {
        DiagnosisResult r = DiagnosisResult.of(
                DiagnosisCategory.NETWORK_ERROR, 0.85, "命中网络异常文字", "重跑即可");
        DiagnosisResult n = r.normalized(0.5);
        assertThat(n.getCategory()).isEqualTo(DiagnosisCategory.NETWORK_ERROR);
        assertThat(n.getBucket()).isEqualTo(Bucket.ENV);
    }
}

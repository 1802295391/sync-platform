package com.sync.api.service;

import com.sync.core.entity.ReplayStepLog;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class DiagnosisEvalServiceTest {

    private final DiagnosisEvalService service = new DiagnosisEvalService();

    private ReplayStepLog log(String predicted, String predictedBucket, String label) {
        ReplayStepLog l = new ReplayStepLog();
        l.setDiagCategory(predicted);
        l.setDiagBucket(predictedBucket);
        l.setDiagLabel(label);
        return l;
    }

    @Test
    void computesAccuracyAndBucketAccuracy() {
        // 3 条:2 条 category 命中,第 3 条 category 错但 bucket 仍对(都是 REAL)
        List<ReplayStepLog> logs = List.of(
                log("NETWORK_ERROR", "ENV", "NETWORK_ERROR"),
                log("TARGET_MISSING", "REAL", "TARGET_MISSING"),
                log("TARGET_MISSING", "REAL", "ASSERTION_MISMATCH"));

        DiagnosisEvalService.EvalResult r = service.evaluate(logs);

        assertThat(r.getTotal()).isEqualTo(3);
        assertThat(r.getCorrect()).isEqualTo(2);
        assertThat(r.getAccuracy()).isCloseTo(2.0 / 3, within(1e-9));
        assertThat(r.getBucketCorrect()).isEqualTo(3); // ENV/ENV, REAL/REAL, REAL/REAL
        assertThat(r.getBucketAccuracy()).isCloseTo(1.0, within(1e-9));
    }

    @Test
    void emptyInputYieldsZeroAccuracyNotNaN() {
        DiagnosisEvalService.EvalResult r = service.evaluate(List.of());
        assertThat(r.getTotal()).isEqualTo(0);
        assertThat(r.getAccuracy()).isEqualTo(0.0);
        assertThat(r.getBucketAccuracy()).isEqualTo(0.0);
        assertThat(r.getMatrix()).isEmpty();
    }

    @Test
    void confusionMatrixCountsPredictedActualPairs() {
        List<ReplayStepLog> logs = List.of(
                log("TARGET_MISSING", "REAL", "ASSERTION_MISMATCH"),
                log("TARGET_MISSING", "REAL", "ASSERTION_MISMATCH"),
                log("NETWORK_ERROR", "ENV", "NETWORK_ERROR"));

        DiagnosisEvalService.EvalResult r = service.evaluate(logs);

        assertThat(r.getMatrix()).anySatisfy(cell -> {
            if ("TARGET_MISSING".equals(cell.getPredicted())
                    && "ASSERTION_MISMATCH".equals(cell.getActual())) {
                assertThat(cell.getCount()).isEqualTo(2);
            }
        });
        assertThat(r.getMatrix()).anySatisfy(cell -> {
            if ("NETWORK_ERROR".equals(cell.getPredicted())
                    && "NETWORK_ERROR".equals(cell.getActual())) {
                assertThat(cell.getCount()).isEqualTo(1);
            }
        });
    }
}

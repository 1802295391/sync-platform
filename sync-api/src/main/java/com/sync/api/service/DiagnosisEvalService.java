package com.sync.api.service;

import com.sync.core.entity.ReplayStepLog;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DiagnosisEvalService {

    public EvalResult evaluate(List<ReplayStepLog> labeled) {
        int total = labeled.size();
        int correct = 0;
        int bucketCorrect = 0;
        // key: predicted + "|" + actual
        Map<String, Integer> matrixCounts = new LinkedHashMap<>();

        for (ReplayStepLog l : labeled) {
            String predicted = l.getDiagCategory();
            String actual    = l.getDiagLabel();
            if (predicted != null && predicted.equals(actual)) {
                correct++;
            }
            if (bucketOf(predicted).equals(bucketOf(actual))) {
                bucketCorrect++;
            }
            String key = predicted + "|" + actual;
            matrixCounts.merge(key, 1, Integer::sum);
        }

        List<ConfusionCell> matrix = new ArrayList<>();
        for (Map.Entry<String, Integer> e : matrixCounts.entrySet()) {
            String[] parts = e.getKey().split("\\|", 2);
            matrix.add(new ConfusionCell(parts[0], parts.length > 1 ? parts[1] : "", e.getValue()));
        }

        double accuracy       = total == 0 ? 0.0 : (double) correct / total;
        double bucketAccuracy = total == 0 ? 0.0 : (double) bucketCorrect / total;
        return new EvalResult(total, correct, accuracy, bucketCorrect, bucketAccuracy, matrix);
    }

    /** 由 category 名推 bucket;预测列已有 diag_bucket,但 actual(标注)只有 category,统一用映射。 */
    private static String bucketOf(String category) {
        if (category == null) return "UNKNOWN";
        return switch (category) {
            case "APP_CRASH", "POPUP_INTERCEPT", "NETWORK_ERROR", "WRONG_PAGE" -> "ENV";
            case "TARGET_MISSING", "ASSERTION_MISMATCH" -> "REAL";
            default -> "UNKNOWN";
        };
    }

    @Data
    public static class EvalResult {
        private final int total;
        private final int correct;
        private final double accuracy;
        private final int bucketCorrect;
        private final double bucketAccuracy;
        private final List<ConfusionCell> matrix;
    }

    @Data
    public static class ConfusionCell {
        private final String predicted;
        private final String actual;
        private final int count;
    }
}

package com.sync.api.controller;

import com.sync.api.service.DiagnosisEvalService;
import com.sync.core.entity.ReplayStepLog;
import com.sync.core.repository.ReplayStepLogRepository;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/diagnosis")
@RequiredArgsConstructor
public class DiagnosisController {

    private final ReplayStepLogRepository stepLogRepo;
    private final DiagnosisEvalService    evalService;

    /** 人工标注某条失败步骤的真实根因。 */
    @PutMapping("/{stepLogId}/label")
    public ResponseEntity<Void> label(@PathVariable Long stepLogId,
                                      @RequestBody LabelRequest req) {
        return stepLogRepo.findById(stepLogId)
                .map(log -> {
                    log.setDiagLabel(req.getLabel());
                    stepLogRepo.save(log);
                    return ResponseEntity.noContent().<Void>build();
                })
                .orElseGet(() -> ResponseEntity.notFound().<Void>build());
    }

    /** 在已标注样本上计算准确率 + 混淆矩阵。 */
    @GetMapping("/eval")
    public DiagnosisEvalService.EvalResult eval() {
        java.util.List<ReplayStepLog> labeled = stepLogRepo.findByDiagLabelIsNotNull();
        return evalService.evaluate(labeled);
    }

    @Data
    public static class LabelRequest {
        private String label;
    }
}

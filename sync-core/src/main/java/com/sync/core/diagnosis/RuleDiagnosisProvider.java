package com.sync.core.diagnosis;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * v1 规则诊断:读整屏 OCR 文字 + 异常类型 + 期望文字做匹配。
 * 规则按顺序,首个命中即采纳,最后统一阈值降级。
 */
@Component
public class RuleDiagnosisProvider implements DiagnosisProvider {

    private static final double THRESHOLD = 0.5;

    private static final List<String> NETWORK_KW = List.of(
            "无网络", "网络异常", "网络错误", "加载失败", "请检查网络",
            "连接超时", "网络不可用", "无法连接");

    private static final List<String> POPUP_KW = List.of(
            "允许", "同意", "稍后再说", "立即更新", "版本更新", "权限",
            "跳过广告", "知道了", "去开启", "暂不");

    /** 整屏文字条数 ≤ 此值视为疑似空白/桌面。 */
    private static final int BLANK_SCREEN_MAX_ITEMS = 2;

    @Override
    public DiagnosisResult diagnose(FailureContext ctx) {
        List<String> ocr = ctx.getOcrTexts() != null ? ctx.getOcrTexts() : List.of();
        String exType = ctx.getExceptionType() != null ? ctx.getExceptionType() : "";
        String target = ctx.getTargetText();
        boolean targetVisible = target != null && !target.isBlank()
                && ocr.stream().anyMatch(t -> t != null && t.contains(target));

        DiagnosisResult raw;

        if (containsAny(ocr, NETWORK_KW)) {
            raw = DiagnosisResult.of(DiagnosisCategory.NETWORK_ERROR, 0.85,
                    "整屏 OCR 命中网络异常关键词", "环境问题,恢复网络后重跑");
        } else if (!targetVisible && containsAny(ocr, POPUP_KW)) {
            raw = DiagnosisResult.of(DiagnosisCategory.POPUP_INTERCEPT, 0.7,
                    "整屏命中弹窗关键词且目标文字不可见,疑似被弹窗遮挡",
                    "环境问题,关闭弹窗后重跑");
        } else if ("AssertionFailedException".equals(exType)) {
            raw = DiagnosisResult.of(DiagnosisCategory.ASSERTION_MISMATCH, 0.75,
                    "断言期望的文字未出现,但页面有内容", "真实差异,确认用例预期或应用行为");
        } else if ("OcrTextNotFoundException".equals(exType)
                && ocr.size() <= BLANK_SCREEN_MAX_ITEMS) {
            raw = DiagnosisResult.of(DiagnosisCategory.APP_CRASH, 0.6,
                    "整屏几乎无文字,疑似 App 未在前台或已崩溃", "环境问题,重启 App 后重跑");
        } else if ("OcrTextNotFoundException".equals(exType) && !targetVisible) {
            raw = DiagnosisResult.of(DiagnosisCategory.TARGET_MISSING, 0.65,
                    "页面有内容但目标文字确实不存在", "真实差异,检查用例目标是否已变更");
        } else {
            raw = DiagnosisResult.of(DiagnosisCategory.UNKNOWN, 0.3,
                    "证据不足,无法可靠归因", "建议人工查看失败截图");
        }

        return raw.normalized(THRESHOLD);
    }

    private static boolean containsAny(List<String> ocr, List<String> keywords) {
        for (String line : ocr) {
            if (line == null) continue;
            for (String kw : keywords) {
                if (line.contains(kw)) return true;
            }
        }
        return false;
    }
}

package com.sync.core.diagnosis;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RuleDiagnosisProviderTest {

    private final RuleDiagnosisProvider provider = new RuleDiagnosisProvider();

    private FailureContext ctx(String actionType, String target, String exType,
                               String exMsg, List<String> ocr) {
        return FailureContext.builder()
                .actionType(actionType).targetText(target)
                .exceptionType(exType).exceptionMessage(exMsg)
                .ocrTexts(ocr).priorStepDescs(List.of()).failureImgBase64("")
                .build();
    }

    @Test
    void networkKeywordYieldsNetworkError() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("网络异常", "请检查网络", "重试")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.NETWORK_ERROR);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
        assertThat(r.getConfidence()).isGreaterThanOrEqualTo(0.5);
    }

    @Test
    void popupKeywordWithMissingTargetYieldsPopupIntercept() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("应用需要获取权限", "允许", "拒绝")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.POPUP_INTERCEPT);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
    }

    @Test
    void assertExceptionYieldsAssertionMismatch() {
        DiagnosisResult r = provider.diagnose(ctx(
                "ASSERT", "订单提交成功", "AssertionFailedException",
                "断言失败,未找到: 订单提交成功",
                List.of("我的订单", "订单详情", "待付款")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.ASSERTION_MISMATCH);
        assertThat(r.getBucket()).isEqualTo(Bucket.REAL);
    }

    @Test
    void blankScreenWithOcrNotFoundYieldsAppCrash() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("设置")));   // 屏幕几乎空白
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.APP_CRASH);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
    }

    @Test
    void ocrNotFoundWithRichScreenYieldsTargetMissing() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("商品详情", "加入购物车", "客服", "收藏", "分享", "评价")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.TARGET_MISSING);
        assertThat(r.getBucket()).isEqualTo(Bucket.REAL);
    }

    @Test
    void noSignalYieldsUnknown() {
        DiagnosisResult r = provider.diagnose(ctx(
                "SWIPE", null, "RuntimeException", "adb 执行失败",
                List.of("首页", "我的", "消息", "购物车")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.UNKNOWN);
        assertThat(r.getBucket()).isEqualTo(Bucket.UNKNOWN);
    }
}

package com.sync.core.vlm;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class VlmLocateResultTest {

    @Test
    void notFoundReturnsStableEmptyResult() {
        VlmLocateResult result = VlmLocateResult.notFound("mock", "TARGET_NOT_FOUND");

        assertThat(result.found()).isFalse();
        assertThat(result.matchedText()).isNull();
        assertThat(result.boundingBox()).isNull();
        assertThat(result.clickPoint()).isNull();
        assertThat(result.confidence()).isZero();
        assertThat(result.provider()).isEqualTo("mock");
        assertThat(result.reasonCode()).isEqualTo("TARGET_NOT_FOUND");
    }
}

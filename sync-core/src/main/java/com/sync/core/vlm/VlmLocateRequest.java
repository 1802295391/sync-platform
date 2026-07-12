package com.sync.core.vlm;

import java.util.List;

/**
 * Provider-neutral input for visual element location.
 *
 * <p>All point and bounding-box coordinates are normalized to the inclusive
 * {@code [0, 1]} range. Reserved context fields may be {@code null}; reserved
 * candidate collections are represented as an empty immutable list.</p>
 */
public record VlmLocateRequest(
        String actionType,
        String targetText,
        String instruction,
        String screenshotBase64,
        ScreenInfo screen,
        Point recordedHint,
        List<OcrCandidate> ocrCandidates,
        StepContext stepContext,
        PageKnowledge pageKnowledge) {

    public VlmLocateRequest {
        ocrCandidates = ocrCandidates == null ? List.of() : List.copyOf(ocrCandidates);
    }

    /** A normalized location. */
    public record Point(double x, double y) {}

    /** A normalized rectangle whose right/bottom edges exceed left/top. */
    public record BoundingBox(double left, double top, double right, double bottom) {}

    /** Pixel dimensions of the source screenshot. */
    public record ScreenInfo(int width, int height) {}

    /** Reserved weak OCR evidence. */
    public record OcrCandidate(String text, double confidence, BoundingBox boundingBox) {}

    /** Reserved descriptions of the neighboring replay steps. */
    public record StepContext(
            String previousType,
            String previousDescription,
            String currentType,
            String currentDescription,
            String nextType,
            String nextDescription) {}

    /** Reserved page-specific semantic hints. */
    public record PageKnowledge(
            String pageId,
            List<String> pageFeatures,
            String targetSemantics,
            List<String> dangerousElements) {

        public PageKnowledge {
            pageFeatures = pageFeatures == null ? List.of() : List.copyOf(pageFeatures);
            dangerousElements = dangerousElements == null
                    ? List.of()
                    : List.copyOf(dangerousElements);
        }
    }
}

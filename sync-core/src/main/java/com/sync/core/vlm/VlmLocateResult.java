package com.sync.core.vlm;

import com.sync.core.vlm.VlmLocateRequest.BoundingBox;
import com.sync.core.vlm.VlmLocateRequest.Point;

/** Provider-neutral visual location candidate. */
public record VlmLocateResult(
        boolean found,
        String matchedText,
        BoundingBox boundingBox,
        Point clickPoint,
        double confidence,
        String reasonCode,
        String provider) {

    public static VlmLocateResult notFound(String provider, String reason) {
        return new VlmLocateResult(false, null, null, null, 0.0, reason, provider);
    }
}

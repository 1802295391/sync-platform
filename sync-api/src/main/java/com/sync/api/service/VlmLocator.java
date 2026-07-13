package com.sync.api.service;

import com.sync.api.config.VlmLocatorProperties;
import com.sync.core.vlm.VlmLocateRequest;
import com.sync.core.vlm.VlmLocateRequest.BoundingBox;
import com.sync.core.vlm.VlmLocateRequest.Point;
import com.sync.core.vlm.VlmLocateResult;
import com.sync.core.vlm.VlmProvider;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class VlmLocator {
    private final VlmLocatorProperties properties;
    private final VlmProviderResolver providerResolver;

    public VlmLocator(VlmLocatorProperties properties, VlmProviderResolver providerResolver) {
        this.properties = properties;
        this.providerResolver = providerResolver;
    }

    public LocateDecision locate(VlmLocateRequest request) {
        if (!properties.isEnabled()) return rejected("DISABLED");
        Optional<VlmProvider> selectedProvider = providerResolver.resolve(properties.getProvider());
        if (selectedProvider.isEmpty()) return rejected("UNKNOWN_PROVIDER");

        VlmLocateResult result;
        try {
            result = selectedProvider.get().locate(request);
        } catch (RuntimeException exception) {
            return rejected("PROVIDER_ERROR");
        }
        if (result == null) return rejected("PROVIDER_ERROR");
        if (!result.found()) return rejected(result.reasonCode() == null ? "NOT_FOUND" : result.reasonCode(), result);
        if (!Double.isFinite(result.confidence()) || result.confidence() < properties.getConfidenceThreshold()) {
            return rejected("LOW_CONFIDENCE", result);
        }

        BoundingBox box = result.boundingBox();
        Point point = result.clickPoint();
        if (box == null || point == null || !validCoordinate(box.left()) || !validCoordinate(box.top())
                || !validCoordinate(box.right()) || !validCoordinate(box.bottom())
                || !validCoordinate(point.x()) || !validCoordinate(point.y())) {
            return rejected("INVALID_COORDINATES", result);
        }
        if (box.left() >= box.right() || box.top() >= box.bottom()) return rejected("INVALID_BBOX", result);
        if (point.x() < box.left() || point.x() > box.right() || point.y() < box.top() || point.y() > box.bottom()) {
            return rejected("POINT_OUTSIDE_BBOX", result);
        }
        if ((box.right() - box.left()) * (box.bottom() - box.top()) > properties.getMaxBboxAreaRatio()) {
            return rejected("BBOX_TOO_LARGE", result);
        }
        if (point.y() < properties.getTopUnsafeRatio() || point.y() > 1 - properties.getBottomUnsafeRatio()) {
            return rejected("UNSAFE_AREA", result);
        }

        Point hint = request.recordedHint();
        if (hint != null && (!validCoordinate(hint.x()) || !validCoordinate(hint.y())
                || Math.hypot(point.x() - hint.x(), point.y() - hint.y()) > properties.getMaxHintDistance())) {
            return rejected("HINT_TOO_FAR", result);
        }
        String matchedText = result.matchedText();
        if (matchedText != null && !matchedText.isBlank() && !textMatches(request.targetText(), matchedText)) {
            return rejected("TEXT_MISMATCH", result);
        }
        return new LocateDecision(true, Optional.of(result), "ACCEPTED");
    }

    private static boolean validCoordinate(double value) {
        return Double.isFinite(value) && value >= 0 && value <= 1;
    }

    private static boolean textMatches(String target, String matched) {
        return target != null && (target.equals(matched) || target.contains(matched) || matched.contains(target));
    }

    private static LocateDecision rejected(String reason) {
        return new LocateDecision(false, Optional.empty(), reason);
    }

    private static LocateDecision rejected(String reason, VlmLocateResult result) {
        return new LocateDecision(false, Optional.of(result), reason);
    }

    public record LocateDecision(boolean accepted, Optional<VlmLocateResult> result, String reason) {}
}

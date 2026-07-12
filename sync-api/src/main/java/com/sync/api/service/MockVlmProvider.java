package com.sync.api.service;

import com.sync.api.config.VlmLocatorProperties;
import com.sync.api.config.VlmLocatorProperties.MockResponse;
import com.sync.core.vlm.VlmLocateRequest;
import com.sync.core.vlm.VlmLocateRequest.BoundingBox;
import com.sync.core.vlm.VlmLocateRequest.Point;
import com.sync.core.vlm.VlmLocateResult;
import com.sync.core.vlm.VlmProvider;
import org.springframework.stereotype.Component;

import java.util.List;

@Component("mock")
public class MockVlmProvider implements VlmProvider {
    private final VlmLocatorProperties properties;

    public MockVlmProvider(VlmLocatorProperties properties) {
        this.properties = properties;
    }

    @Override
    public VlmLocateResult locate(VlmLocateRequest request) {
        MockResponse response = properties.getMock().getResponses().get(request.targetText());
        if (response == null) {
            return VlmLocateResult.notFound("mock", "MOCK_NOT_CONFIGURED");
        }
        if (!response.isFound()) {
            String reason = response.getReasonCode() == null ? "MOCK_NOT_FOUND" : response.getReasonCode();
            return VlmLocateResult.notFound("mock", reason);
        }
        return new VlmLocateResult(true, response.getMatchedText(), bbox(response.getBbox()),
                point(response.getClickPoint()), response.getConfidence(), response.getReasonCode(), "mock");
    }

    private static BoundingBox bbox(List<Double> values) {
        return values == null || values.size() != 4 ? null
                : new BoundingBox(values.get(0), values.get(1), values.get(2), values.get(3));
    }

    private static Point point(List<Double> values) {
        return values == null || values.size() != 2 ? null : new Point(values.get(0), values.get(1));
    }
}

package com.sync.api.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@ConfigurationProperties(prefix = "vlm.locator")
public class VlmLocatorProperties {
    private boolean enabled = false;
    private String provider = "mock";
    private double confidenceThreshold = 0.85;
    private double maxHintDistance = 0.35;
    private double maxBboxAreaRatio = 0.35;
    private double topUnsafeRatio = 0.03;
    private double bottomUnsafeRatio = 0.04;
    private Mock mock = new Mock();

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public double getConfidenceThreshold() { return confidenceThreshold; }
    public void setConfidenceThreshold(double confidenceThreshold) { this.confidenceThreshold = confidenceThreshold; }
    public double getMaxHintDistance() { return maxHintDistance; }
    public void setMaxHintDistance(double maxHintDistance) { this.maxHintDistance = maxHintDistance; }
    public double getMaxBboxAreaRatio() { return maxBboxAreaRatio; }
    public void setMaxBboxAreaRatio(double maxBboxAreaRatio) { this.maxBboxAreaRatio = maxBboxAreaRatio; }
    public double getTopUnsafeRatio() { return topUnsafeRatio; }
    public void setTopUnsafeRatio(double topUnsafeRatio) { this.topUnsafeRatio = topUnsafeRatio; }
    public double getBottomUnsafeRatio() { return bottomUnsafeRatio; }
    public void setBottomUnsafeRatio(double bottomUnsafeRatio) { this.bottomUnsafeRatio = bottomUnsafeRatio; }
    public Mock getMock() { return mock; }
    public void setMock(Mock mock) { this.mock = mock == null ? new Mock() : mock; }

    public static class Mock {
        private Map<String, MockResponse> responses = new LinkedHashMap<>();

        public Map<String, MockResponse> getResponses() { return responses; }
        public void setResponses(Map<String, MockResponse> responses) {
            this.responses = responses == null ? new LinkedHashMap<>() : new LinkedHashMap<>(responses);
        }
    }

    public static class MockResponse {
        private boolean found;
        private String matchedText;
        private double confidence;
        private List<Double> bbox;
        private List<Double> clickPoint;
        private String reasonCode;

        public boolean isFound() { return found; }
        public void setFound(boolean found) { this.found = found; }
        public String getMatchedText() { return matchedText; }
        public void setMatchedText(String matchedText) { this.matchedText = matchedText; }
        public double getConfidence() { return confidence; }
        public void setConfidence(double confidence) { this.confidence = confidence; }
        public List<Double> getBbox() { return bbox; }
        public void setBbox(List<Double> bbox) { this.bbox = bbox; }
        public List<Double> getClickPoint() { return clickPoint; }
        public void setClickPoint(List<Double> clickPoint) { this.clickPoint = clickPoint; }
        public String getReasonCode() { return reasonCode; }
        public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }
    }
}

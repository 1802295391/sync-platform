package com.sync.api.service;

import com.sync.api.config.VlmLocatorProperties;
import com.sync.core.vlm.VlmLocateRequest;
import com.sync.core.vlm.VlmLocateRequest.BoundingBox;
import com.sync.core.vlm.VlmLocateRequest.Point;
import com.sync.core.vlm.VlmLocateResult;
import com.sync.core.vlm.VlmProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class VlmLocatorTest {

    @Test
    void propertiesHaveSafeSpecificationDefaults() {
        VlmLocatorProperties properties = new VlmLocatorProperties();

        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.getProvider()).isEqualTo("mock");
        assertThat(properties.getConfidenceThreshold()).isEqualTo(.85);
        assertThat(properties.getMaxHintDistance()).isEqualTo(.35);
        assertThat(properties.getMaxBboxAreaRatio()).isEqualTo(.35);
        assertThat(properties.getTopUnsafeRatio()).isEqualTo(.03);
        assertThat(properties.getBottomUnsafeRatio()).isEqualTo(.04);
        assertThat(properties.getMock().getResponses()).isEmpty();
    }

    @Test
    void acceptsValidResult() {
        VlmLocateResult result = result("Confirm", new BoundingBox(.4, .4, .6, .6), new Point(.5, .5), .9);

        VlmLocator.LocateDecision decision = locator(enabledProperties(), ignored -> result).locate(request("Confirm", new Point(.5, .5)));

        assertThat(decision.accepted()).isTrue();
        assertThat(decision.result()).contains(result);
        assertThat(decision.reason()).isEqualTo("ACCEPTED");
    }

    @Test
    void selectsConfiguredProviderFromResolver() {
        VlmLocatorProperties properties = enabledProperties();
        properties.setProvider("selected");
        VlmLocateResult selected = result("Confirm", box(), point(), .9);
        VlmProvider ignored = request -> { throw new AssertionError("unselected provider must not be called"); };

        VlmLocator locator = new VlmLocator(properties,
                new VlmProviderResolver(Map.of("ignored", ignored, "selected", request -> selected)));

        assertThat(locator.locate(request("Confirm", point())).result()).contains(selected);
    }

    @Test
    void rejectsUnknownConfiguredProviderWithoutCallingAnyProvider() {
        VlmLocatorProperties properties = enabledProperties();
        properties.setProvider("missing");
        VlmProvider provider = request -> { throw new AssertionError("provider must not be called"); };

        assertRejected(new VlmLocator(properties, new VlmProviderResolver(Map.of("known", provider))),
                "UNKNOWN_PROVIDER");
    }

    @Test
    void rejectsWhenDisabledWithoutCallingProvider() {
        VlmLocatorProperties properties = enabledProperties();
        properties.setEnabled(false);
        VlmProvider provider = ignored -> { throw new AssertionError("provider must not be called"); };

        assertRejected(locator(properties, provider), "DISABLED");
    }

    @Test
    void rejectsNotFoundUsingProviderReason() {
        VlmProvider provider = ignored -> VlmLocateResult.notFound("mock", "TARGET_NOT_FOUND");

        assertRejected(locator(enabledProperties(), provider), "TARGET_NOT_FOUND");
    }

    @Test
    void rejectsLowConfidence() {
        VlmLocateResult result = result("Confirm", box(), point(), .849);
        VlmLocator.LocateDecision decision = locator(enabledProperties(), ignored -> result)
                .locate(request("Confirm", point()));

        assertThat(decision.accepted()).isFalse();
        assertThat(decision.result()).contains(result);
        assertThat(decision.reason()).isEqualTo("LOW_CONFIDENCE");
    }

    @ParameterizedTest
    @MethodSource("invalidCoordinateResults")
    void rejectsNonFiniteOrOutOfRangeCoordinates(VlmLocateResult result) {
        assertRejected(result, "INVALID_COORDINATES");
    }

    static Stream<VlmLocateResult> invalidCoordinateResults() {
        return Stream.of(
                result("Confirm", new BoundingBox(Double.NaN, .4, .6, .6), point(), .9),
                result("Confirm", new BoundingBox(.4, .4, 1.01, .6), point(), .9),
                result("Confirm", box(), new Point(Double.POSITIVE_INFINITY, .5), .9),
                result("Confirm", box(), new Point(.5, -.01), .9));
    }

    @ParameterizedTest
    @MethodSource("invalidBoundingBoxes")
    void rejectsInvalidBoundingBox(BoundingBox boundingBox) {
        assertRejected(result("Confirm", boundingBox, point(), .9), "INVALID_BBOX");
    }

    static Stream<BoundingBox> invalidBoundingBoxes() {
        return Stream.of(new BoundingBox(.6, .4, .4, .6), new BoundingBox(.4, .6, .6, .6));
    }

    @Test
    void rejectsPointOutsideBoundingBox() {
        assertRejected(result("Confirm", box(), new Point(.7, .5), .9), "POINT_OUTSIDE_BBOX");
    }

    @Test
    void rejectsOversizedBoundingBox() {
        assertRejected(result("Confirm", new BoundingBox(0, .1, .7, .7), point(), .9), "BBOX_TOO_LARGE");
    }

    @ParameterizedTest
    @MethodSource("unsafePoints")
    void rejectsUnsafeTopOrBottomArea(Point point) {
        assertRejected(result("Confirm", new BoundingBox(.4, 0, .6, 1), point, .9), "UNSAFE_AREA");
    }

    static Stream<Point> unsafePoints() {
        return Stream.of(new Point(.5, .029), new Point(.5, .961));
    }

    @Test
    void rejectsExcessiveHintDistance() {
        VlmLocateRequest request = request("Confirm", new Point(.1, .1));
        VlmLocateResult result = result("Confirm", box(), point(), .9);

        assertRejected(locator(enabledProperties(), ignored -> result).locate(request), "HINT_TOO_FAR");
    }

    @ParameterizedTest
    @MethodSource("matchingTexts")
    void acceptsEqualOrMutuallyContainingText(String target, String matched) {
        VlmLocateRequest request = request(target, point());
        VlmLocateResult result = result(matched, box(), point(), .9);

        assertThat(locator(enabledProperties(), ignored -> result).locate(request).accepted()).isTrue();
    }

    static Stream<Arguments> matchingTexts() {
        return Stream.of(Arguments.of("Confirm", "Confirm"), Arguments.of("Confirm order", "Confirm"), Arguments.of("Confirm", "Confirm order"), Arguments.of("Confirm", null));
    }

    @Test
    void rejectsMismatchedText() {
        assertRejected(result("Cancel", box(), point(), .9), "TEXT_MISMATCH");
    }

    @Test
    void convertsProviderExceptionToRejection() {
        VlmProvider provider = ignored -> { throw new IllegalStateException("contains-image-data"); };

        assertRejected(locator(enabledProperties(), provider), "PROVIDER_ERROR");
    }

    @Test
    void mockProviderReturnsConfiguredResponseByExactTargetText() {
        VlmLocatorProperties properties = enabledProperties();
        VlmLocatorProperties.MockResponse response = new VlmLocatorProperties.MockResponse();
        response.setFound(true);
        response.setMatchedText("Confirm");
        response.setConfidence(.92);
        response.setBbox(List.of(.4, .4, .6, .6));
        response.setClickPoint(List.of(.5, .5));
        properties.getMock().setResponses(Map.of("Confirm", response));
        MockVlmProvider provider = new MockVlmProvider(properties);

        assertThat(provider.locate(request("Confirm", point())).found()).isTrue();
        assertThat(provider.locate(request("confirm", point())))
                .isEqualTo(VlmLocateResult.notFound("mock", "MOCK_NOT_CONFIGURED"));
    }

    private void assertRejected(VlmLocateResult result, String reason) {
        VlmLocateRequest request = request("Confirm", point());
        assertRejected(locator(enabledProperties(), ignored -> result).locate(request), reason);
    }

    private void assertRejected(VlmLocator locator, String reason) {
        assertRejected(locator.locate(request("Confirm", point())), reason);
    }

    private void assertRejected(VlmLocator.LocateDecision decision, String reason) {
        assertThat(decision.accepted()).isFalse();
        assertThat(decision.reason()).isEqualTo(reason);
    }

    private VlmLocator locator(VlmLocatorProperties properties, VlmProvider provider) {
        return new VlmLocator(properties, new VlmProviderResolver(Map.of("mock", provider)));
    }

    private static VlmLocatorProperties enabledProperties() {
        VlmLocatorProperties properties = new VlmLocatorProperties();
        properties.setEnabled(true);
        return properties;
    }

    private static VlmLocateRequest request(String targetText, Point hint) {
        return new VlmLocateRequest("tap", targetText, "locate", "image", new VlmLocateRequest.ScreenInfo(100, 200), hint, List.of(), null, null);
    }

    private static VlmLocateResult result(String text, BoundingBox box, Point point, double confidence) {
        return new VlmLocateResult(true, text, box, point, confidence, null, "mock");
    }

    private static BoundingBox box() { return new BoundingBox(.4, .4, .6, .6); }
    private static Point point() { return new Point(.5, .5); }
}

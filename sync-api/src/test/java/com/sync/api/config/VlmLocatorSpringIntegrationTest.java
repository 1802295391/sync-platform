package com.sync.api.config;

import com.sync.api.service.MockVlmProvider;
import com.sync.api.service.VlmLocator;
import com.sync.api.service.VlmProviderResolver;
import com.sync.core.vlm.VlmLocateRequest;
import com.sync.core.vlm.VlmProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class VlmLocatorSpringIntegrationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfiguration.class)
            .withPropertyValues(
                    "vlm.locator.enabled=true",
                    "vlm.locator.provider=mock",
                    "vlm.locator.confidence-threshold=0.91",
                    "vlm.locator.max-hint-distance=0.32",
                    "vlm.locator.max-bbox-area-ratio=0.30",
                    "vlm.locator.top-unsafe-ratio=0.02",
                    "vlm.locator.bottom-unsafe-ratio=0.05",
                    "vlm.locator.mock.responses[确认].found=true",
                    "vlm.locator.mock.responses[确认].matched-text=确认",
                    "vlm.locator.mock.responses[确认].confidence=0.93",
                    "vlm.locator.mock.responses[确认].bbox[0]=0.4",
                    "vlm.locator.mock.responses[确认].bbox[1]=0.4",
                    "vlm.locator.mock.responses[确认].bbox[2]=0.6",
                    "vlm.locator.mock.responses[确认].bbox[3]=0.6",
                    "vlm.locator.mock.responses[确认].click-point[0]=0.5",
                    "vlm.locator.mock.responses[确认].click-point[1]=0.5");

    @Test
    void bindsYamlShapedPropertiesAndResolvesConfiguredProviderWithMultipleProvidersPresent() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            VlmLocatorProperties properties = context.getBean(VlmLocatorProperties.class);
            assertThat(properties.getConfidenceThreshold()).isEqualTo(.91);
            assertThat(properties.getMock().getResponses()).containsKey("确认");
            assertThat(context.getBeansOfType(VlmProvider.class)).hasSize(2);

            VlmLocator.LocateDecision decision = context.getBean(VlmLocator.class).locate(request("确认"));
            assertThat(decision.accepted()).isTrue();
            assertThat(decision.result().orElseThrow().provider()).isEqualTo("mock");
        });
    }

    @Test
    void invalidExternallyConfiguredSafetyValueFailsAtStartup() {
        contextRunner.withPropertyValues("vlm.locator.confidence-threshold=1.01")
                .run(context -> assertThat(context).hasFailed());
    }

    private static VlmLocateRequest request(String target) {
        return new VlmLocateRequest("TAP_TEXT", target, "点击文字为「" + target + "」的可交互控件", "secret",
                new VlmLocateRequest.ScreenInfo(100, 200), new VlmLocateRequest.Point(.5, .5),
                List.of(), null, null);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(VlmLocatorProperties.class)
    @Import({MockVlmProvider.class, VlmProviderResolver.class, VlmLocator.class})
    static class TestConfiguration {
        @Bean("other")
        VlmProvider otherProvider() {
            return request -> { throw new AssertionError("wrong provider selected"); };
        }
    }
}

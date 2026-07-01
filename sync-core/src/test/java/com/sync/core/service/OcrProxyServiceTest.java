package com.sync.core.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OcrProxyServiceTest {

    @Mock RestTemplate restTemplate;
    @InjectMocks OcrProxyService ocrProxyService;

    @Test
    void shouldReturnCoordinatesWhenTextFound() {
        Map<String, Object> mockResponse = Map.of(
            "x", 0.45, "y", 0.32, "found", true
        );
        when(restTemplate.postForObject(anyString(), any(), eq(Map.class)))
            .thenReturn(mockResponse);

        OcrProxyService.OcrClickResult result =
            ocrProxyService.clickByText("base64imagedata", "立即下单", 0.5, 0.5);

        assertThat(result.isFound()).isTrue();
        assertThat(result.getX()).isEqualTo(0.45);
        assertThat(result.getY()).isEqualTo(0.32);
    }
}

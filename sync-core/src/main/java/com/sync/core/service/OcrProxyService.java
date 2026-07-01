package com.sync.core.service;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class OcrProxyService {

    @Value("${ocr.service.url:http://localhost:8000}")
    private String ocrServiceUrl;

    private final RestTemplate restTemplate;

    /**
     * 在图像中查找 text，返回归一化点击坐标。
     * hintX/hintY 为主控点击位置（0~1），多个匹配时取最近的。
     */
    public OcrClickResult clickByText(String imageBase64, String text,
                                      double hintX, double hintY) {
        return clickByText(imageBase64, text, hintX, hintY, ClickOptions.strict());
    }

    /**
     * 带调参的文字点击查找，用于回放重试逐级放宽。
     */
    public OcrClickResult clickByText(String imageBase64, String text,
                                      double hintX, double hintY, ClickOptions opts) {
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> request = new java.util.HashMap<>();
            request.put("image",  imageBase64);
            request.put("text",   text);
            request.put("hint_x", hintX);
            request.put("hint_y", hintY);
            request.put("full_image",         opts.isFullImage());
            request.put("edit_dist_floor",    opts.getEditDistFloor());
            request.put("min_confidence",     opts.getMinConfidence());
            request.put("max_hint_dist",      opts.getMaxHintDist());
            request.put("substring_fallback", opts.isSubstringFallback());
            request.put("unique_accept",      opts.isUniqueAccept());
            @SuppressWarnings("unchecked")
            Map<String, Object> response = restTemplate.postForObject(
                ocrServiceUrl + "/ocr/click_by_text", request, Map.class);

            if (response == null) return OcrClickResult.notFound();
            boolean found = Boolean.TRUE.equals(response.get("found"));
            if (!found) {
                log.info("[OCR] click_by_text text='{}' found=false elapsed={}ms",
                        text, System.currentTimeMillis() - start);
                return OcrClickResult.notFound();
            }

            Object xObj = response.get("x");
            Object yObj = response.get("y");
            if (xObj == null || yObj == null) {
                log.warn("OCR response missing coordinates");
                return OcrClickResult.notFound();
            }
            double x = ((Number) xObj).doubleValue();
            double y = ((Number) yObj).doubleValue();
            log.info("[OCR] click_by_text text='{}' x={} y={} elapsed={}ms",
                    text, x, y, System.currentTimeMillis() - start);
            return OcrClickResult.found(x, y);
        } catch (Exception e) {
            log.error("OCR click_by_text failed: {} elapsed={}ms",
                    e.getMessage(), System.currentTimeMillis() - start);
            return OcrClickResult.notFound();
        }
    }

    /**
     * 在图像中找离 hint 最近的文字，返回文字内容和归一化坐标。
     */
    public NearestTextResult nearestText(String imageBase64, double hintX, double hintY) {
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> request = Map.of(
                "image",  imageBase64,
                "hint_x", hintX,
                "hint_y", hintY
            );
            @SuppressWarnings("unchecked")
            Map<String, Object> response = restTemplate.postForObject(
                ocrServiceUrl + "/ocr/nearest_text", request, Map.class);

            if (response == null) return NearestTextResult.notFound();
            boolean found = Boolean.TRUE.equals(response.get("found"));
            if (!found) {
                log.info("[OCR] nearest_text found=false elapsed={}ms", System.currentTimeMillis() - start);
                return NearestTextResult.notFound();
            }

            String text = (String) response.get("text");
            double x = ((Number) response.get("x")).doubleValue();
            double y = ((Number) response.get("y")).doubleValue();
            log.info("[OCR] nearest_text text='{}' x={} y={} elapsed={}ms",
                    text, x, y, System.currentTimeMillis() - start);
            return NearestTextResult.found(text, x, y);
        } catch (Exception e) {
            log.error("OCR nearestText service call failed: {}", e.getMessage());
            return NearestTextResult.notFound();
        }
    }

    /**
     * 全图扫描，返回所有识别到的文字和归一化坐标，用于从机预缓存。
     */
    public List<ScanAllItem> scanAll(String imageBase64) {
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> request = Map.of("image", imageBase64);
            @SuppressWarnings("unchecked")
            Map<String, Object> response = restTemplate.postForObject(
                ocrServiceUrl + "/ocr/scan_all", request, Map.class);
            if (response == null) return List.of();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rawItems = (List<Map<String, Object>>) response.get("items");
            if (rawItems == null) return List.of();
            List<ScanAllItem> items = rawItems.stream().map(m -> new ScanAllItem(
                (String) m.get("text"),
                ((Number) m.get("x")).doubleValue(),
                ((Number) m.get("y")).doubleValue()
            )).toList();
            log.info("[OCR] scan_all items={} elapsed={}ms", items.size(), System.currentTimeMillis() - start);
            return items;
        } catch (Exception e) {
            log.error("OCR scan_all failed: {} elapsed={}ms", e.getMessage(), System.currentTimeMillis() - start);
            return List.of();
        }
    }

    @Data
    public static class NearestTextResult {
        private final boolean found;
        private final String text;
        private final double x;
        private final double y;

        public static NearestTextResult found(String text, double x, double y) {
            return new NearestTextResult(true, text, x, y);
        }

        public static NearestTextResult notFound() {
            return new NearestTextResult(false, "", 0, 0);
        }
    }

    @Data
    public static class ScanAllItem {
        private final String text;
        private final double x;
        private final double y;
    }

    @Data
    public static class OcrClickResult {
        private final boolean found;
        private final double x;
        private final double y;

        public static OcrClickResult found(double x, double y) {
            return new OcrClickResult(true, x, y);
        }

        public static OcrClickResult notFound() {
            return new OcrClickResult(false, 0, 0);
        }
    }

    /**
     * click_by_text 调参。三档预设对应回放重试的逐级放宽策略。
     */
    @Data
    public static class ClickOptions {
        private final boolean fullImage;
        private final int     editDistFloor;
        private final double  minConfidence;
        private final double  maxHintDist;
        private final boolean substringFallback;
        private final boolean uniqueAccept;

        /** 第 1 档：hint 局部裁剪 + 严格匹配，覆盖"几乎没动"的快路径。 */
        public static ClickOptions strict() {
            return new ClickOptions(false, 0, 0.6, 0.12, false, false);
        }

        /** 第 2 档：全图 + 宽松匹配 + 唯一即采纳，覆盖"滚动了一点"的常见漂移。 */
        public static ClickOptions loose() {
            return new ClickOptions(true, 1, 0.5, 0.30, true, true);
        }

        /** 第 3 档：全图 + 最宽松 + 取最近无硬门限，最后保底。 */
        public static ClickOptions widest() {
            return new ClickOptions(true, 2, 0.3, 2.0, true, true);
        }
    }

    /**
     * SIFT 模板匹配：在全图中定位模板截图，返回归一化坐标。
     */
    public FindTemplateResult findTemplate(String imageBase64, String templateBase64) {
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> request = Map.of(
                "image",    imageBase64,
                "template", templateBase64
            );
            @SuppressWarnings("unchecked")
            Map<String, Object> response = restTemplate.postForObject(
                ocrServiceUrl + "/ocr/find_template", request, Map.class);
            if (response == null) return FindTemplateResult.notFound();
            boolean found = Boolean.TRUE.equals(response.get("found"));
            if (!found) return FindTemplateResult.notFound();
            double x = ((Number) response.get("x")).doubleValue();
            double y = ((Number) response.get("y")).doubleValue();
            double score = ((Number) response.get("score")).doubleValue();
            log.info("[OCR] find_template found=true x={} y={} score={} elapsed={}ms",
                    x, y, score, System.currentTimeMillis() - start);
            return FindTemplateResult.found(x, y, score);
        } catch (Exception e) {
            log.error("OCR findTemplate failed: {} elapsed={}ms",
                    e.getMessage(), System.currentTimeMillis() - start);
            return FindTemplateResult.notFound();
        }
    }

    @Data
    public static class FindTemplateResult {
        private final boolean found;
        private final double x;
        private final double y;
        private final double score;

        public static FindTemplateResult found(double x, double y, double score) {
            return new FindTemplateResult(true, x, y, score);
        }

        public static FindTemplateResult notFound() {
            return new FindTemplateResult(false, 0, 0, 0);
        }
    }
}

package com.sync.api.controller;

import com.sync.core.service.OcrProxyService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ocr")
@RequiredArgsConstructor
public class OcrController {

    private final OcrProxyService ocrProxyService;

    @PostMapping("/click")
    public ResponseEntity<Map<String, Object>> click(@RequestBody ClickRequest req) {
        OcrProxyService.OcrClickResult result =
            ocrProxyService.clickByText(
                req.getImage(), req.getText(), req.getHintX(), req.getHintY()
            );
        return ResponseEntity.ok(Map.of(
            "found", result.isFound(),
            "x",     result.getX(),
            "y",     result.getY()
        ));
    }

    @PostMapping("/nearest-text")
    public ResponseEntity<Map<String, Object>> nearestText(@RequestBody NearestTextRequest req) {
        OcrProxyService.NearestTextResult result =
            ocrProxyService.nearestText(req.getImage(), req.getHintX(), req.getHintY());
        return ResponseEntity.ok(Map.of(
            "found", result.isFound(),
            "text",  result.getText(),
            "x",     result.getX(),
            "y",     result.getY()
        ));
    }

    @PostMapping("/scan-all")
    public ResponseEntity<Map<String, Object>> scanAll(@RequestBody ScanAllRequest req) {
        List<OcrProxyService.ScanAllItem> items = ocrProxyService.scanAll(req.getImage());
        List<Map<String, Object>> itemMaps = items.stream().map(i -> Map.<String, Object>of(
            "text", i.getText(), "x", i.getX(), "y", i.getY()
        )).toList();
        return ResponseEntity.ok(Map.of("items", itemMaps));
    }

    @Data
    public static class ScanAllRequest {
        private String image;
    }

    @Data
    public static class ClickRequest {
        private String image;
        private String text;
        private double hintX;
        private double hintY;
    }

    @Data
    public static class NearestTextRequest {
        private String image;
        private double hintX;
        private double hintY;
    }
}

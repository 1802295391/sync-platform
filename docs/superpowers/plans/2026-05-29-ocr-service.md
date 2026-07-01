# OCR Service (sync-ocr) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 `sync-ocr/` 模块内实现一个 PaddleOCR FastAPI 服务，接收 base64 截图和目标文字，返回归一化点击坐标，供 `OcrProxyService.java` 调用。

**Architecture:** 分三层：`models.py`（Pydantic 模型）、`ocr_service.py`（OCR 识别 + zoom_in 热区扩展 + 坐标计算）、`main.py`（FastAPI 路由 + lifespan 单例初始化）。Java 端 `OcrProxyService` 和 `OcrController` 增加 `hintX`/`hintY` 字段。

**Tech Stack:** Python 3.10+, PaddleOCR 2.7.3, FastAPI 0.115, uvicorn, OpenCV, pytest + unittest.mock

---

## File Map

| File | Action | Purpose |
|------|--------|---------|
| `sync-ocr/requirements.txt` | Create | Python 依赖 |
| `sync-ocr/start.sh` | Create | 启动脚本 |
| `sync-ocr/README.md` | Create | 安装与启动说明 |
| `sync-ocr/app/__init__.py` | Create | 包标记 |
| `sync-ocr/app/models.py` | Create | Pydantic ClickRequest / ClickResponse |
| `sync-ocr/app/ocr_service.py` | Create | OcrService 类 + zoom_in 算法 |
| `sync-ocr/app/main.py` | Create | FastAPI app，lifespan，路由 |
| `sync-ocr/tests/__init__.py` | Create | 包标记 |
| `sync-ocr/tests/test_ocr_service.py` | Create | zoom_in 单测 + OcrService 单测（mock PaddleOCR） |
| `sync-core/src/main/java/com/sync/core/service/OcrProxyService.java` | Modify | 方法签名加 hintX/hintY，请求 map 加两字段 |
| `sync-api/src/main/java/com/sync/api/controller/OcrController.java` | Modify | ClickRequest 加 hintX/hintY，调用传参 |
| `DEV.md` | Modify | 补充 sync-ocr 启动步骤（第六节之前） |

---

## Task 1: Project scaffold

**Files:**
- Create: `sync-ocr/requirements.txt`
- Create: `sync-ocr/start.sh`
- Create: `sync-ocr/app/__init__.py`
- Create: `sync-ocr/tests/__init__.py`
- Create: `sync-ocr/README.md`

- [ ] **Step 1: 创建目录结构**

```bash
mkdir -p ~/sync-platform/sync-ocr/app
mkdir -p ~/sync-platform/sync-ocr/tests
```

- [ ] **Step 2: 创建 requirements.txt**

创建 `sync-ocr/requirements.txt`：

```
paddlepaddle==2.6.2
paddleocr==2.7.3
fastapi==0.115.0
uvicorn[standard]==0.30.0
opencv-python==4.10.0.84
numpy<2.0
pytest==8.3.2
```

> 注：Mac ARM 使用 `opencv-python`（非 headless），paddlepaddle 2.6.2 支持 Mac ARM CPU。

- [ ] **Step 3: 创建 start.sh**

创建 `sync-ocr/start.sh`：

```bash
#!/bin/bash
cd "$(dirname "$0")"
exec uvicorn app.main:app --host 0.0.0.0 --port 8000
```

```bash
chmod +x ~/sync-platform/sync-ocr/start.sh
```

- [ ] **Step 4: 创建包标记文件**

创建 `sync-ocr/app/__init__.py`（空文件）：
```python
```

创建 `sync-ocr/tests/__init__.py`（空文件）：
```python
```

- [ ] **Step 5: 创建 README.md**

创建 `sync-ocr/README.md`：

```markdown
# sync-ocr

PaddleOCR FastAPI 服务，为 sync-platform 多机同步提供文字识别与坐标定位能力。

## 安装

```bash
cd ~/sync-platform/sync-ocr
pip install -r requirements.txt
```

首次安装约 2~3 分钟（下载 PaddleOCR 模型约需额外 30s，在首次请求时自动下载）。

## 启动

```bash
bash start.sh
# 或
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

服务端口：8000。冷启动（首次加载模型）约 3~5s。

## API

### POST /ocr/click_by_text

请求：
```json
{
  "image":  "<base64 PNG/JPEG>",
  "text":   "确认",
  "hint_x": 0.45,
  "hint_y": 0.32
}
```

响应：
```json
{ "found": true, "x": 0.44, "y": 0.31 }
```

坐标为归一化值（0~1），相对图像宽高。

## 测试

```bash
cd ~/sync-platform/sync-ocr
pytest tests/ -v
```
```

- [ ] **Step 6: Commit**

```bash
cd ~/sync-platform
git add sync-ocr/
git commit -m "chore: scaffold sync-ocr Python module"
```

---

## Task 2: Pydantic models

**Files:**
- Create: `sync-ocr/app/models.py`

- [ ] **Step 1: 创建 models.py**

创建 `sync-ocr/app/models.py`：

```python
from pydantic import BaseModel


class ClickRequest(BaseModel):
    image: str      # base64 编码的 PNG 或 JPEG
    text: str       # 目标文字，精确匹配
    hint_x: float   # 主控点击位置归一化 x（0~1），多个匹配时取最近
    hint_y: float   # 主控点击位置归一化 y（0~1）


class ClickResponse(BaseModel):
    found: bool
    x: float
    y: float
```

- [ ] **Step 2: Commit**

```bash
cd ~/sync-platform
git add sync-ocr/app/models.py
git commit -m "feat(ocr): add Pydantic ClickRequest/ClickResponse models"
```

---

## Task 3: zoom_in 算法（TDD）

**Files:**
- Create: `sync-ocr/tests/test_ocr_service.py`（zoom_in 部分）
- Create: `sync-ocr/app/ocr_service.py`（zoom_in 函数）

- [ ] **Step 1: 安装依赖（仅首次）**

```bash
cd ~/sync-platform/sync-ocr
pip install -r requirements.txt
```

等待安装完成（PaddleOCR 首次需要下载模型，在实际调用时才触发，此处只安装库）。

- [ ] **Step 2: 创建测试文件，写 zoom_in 的失败测试**

创建 `sync-ocr/tests/test_ocr_service.py`：

```python
import math
from unittest.mock import MagicMock, patch

import base64
import numpy as np
import cv2

from app.ocr_service import OcrService, zoom_in, _is_overlapping


# ── helpers ───────────────────────────────────────────────────────────────────

def _encode_white_image(w: int, h: int) -> str:
    """生成 w×h 白色图像并返回 base64 字符串，用于测试。"""
    img = np.full((h, w, 3), 255, dtype=np.uint8)
    _, buf = cv2.imencode(".png", img)
    return base64.b64encode(buf).decode()


# ── zoom_in tests ─────────────────────────────────────────────────────────────

def test_zoom_in_single_box():
    """单个框应直接外扩到最大值。"""
    box = [[10, 10], [50, 10], [50, 30], [10, 30]]
    result = zoom_in([box])
    assert len(result) == 1
    # center preserved: ((0+60)/2, (0+40)/2) = (30, 20) == original (30, 20) ✓
    assert result[0][0] == [0.0, 0.0]
    assert result[0][2] == [60.0, 40.0]


def test_zoom_in_no_overlap():
    """两个相距很远的框，都应外扩到最大 10px。"""
    box1 = [[10, 10], [50, 10], [50, 30], [10, 30]]
    box2 = [[200, 10], [240, 10], [240, 30], [200, 30]]
    result = zoom_in([box1, box2])
    # box1: min_x=0, max_x=60, min_y=0, max_y=40
    assert result[0][0] == [0.0, 0.0]
    assert result[0][2] == [60.0, 40.0]
    # box2: min_x=190, max_x=250, min_y=0, max_y=40
    assert result[1][0] == [190.0, 0.0]
    assert result[1][2] == [250.0, 40.0]


def test_zoom_in_with_overlap():
    """两个相邻框（间距 2px），扩展后应动态收缩至不重叠。"""
    # box1 右边缘 x=50，box2 左边缘 x=52，间距仅 2px
    box1 = [[10, 10], [50, 10], [50, 30], [10, 30]]
    box2 = [[52, 10], [90, 10], [90, 30], [52, 30]]
    result = zoom_in([box1, box2])
    assert not _is_overlapping(result[0], result[1])


# ── OcrService tests ──────────────────────────────────────────────────────────

@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_not_found(MockPaddleOCR):
    """OCR 返回空结果时，click_by_text 应返回 found=False。"""
    mock_instance = MagicMock()
    mock_instance.ocr.return_value = [[]]
    MockPaddleOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "确认", 0.5, 0.5
    )

    assert not found
    assert x == 0.0
    assert y == 0.0


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_single_match(MockPaddleOCR):
    """单个匹配框时，返回其中心点的归一化坐标。"""
    # 图像 400×800；框 [[100,100],[200,100],[200,130],[100,130]]
    # 框中心 px = (150, 115)  →  归一化 x=150/400=0.375, y=115/800=0.14375
    mock_instance = MagicMock()
    box = [[100, 100], [200, 100], [200, 130], [100, 130]]
    mock_instance.ocr.return_value = [[[box, ("确认", 0.99)]]]
    MockPaddleOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "确认", 0.0, 0.0
    )

    assert found
    assert abs(x - 0.375) < 0.01
    assert abs(y - 0.14375) < 0.01


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_multi_match_nearest(MockPaddleOCR):
    """多个同名文字时，返回距 hint 最近的那个。"""
    # 图像 400×800
    # box_top 中心 (150, 115)，box_bot 中心 (150, 700)
    # hint=(0.5, 0.9) → 像素 (200, 720)
    # dist_to_top = hypot(50, 605) ≈ 607，dist_to_bot = hypot(50, 20) ≈ 54
    # 应返回 box_bot
    mock_instance = MagicMock()
    box_top = [[100, 100], [200, 100], [200, 130], [100, 130]]
    box_bot = [[100, 685], [200, 685], [200, 715], [100, 715]]
    mock_instance.ocr.return_value = [
        [[box_top, ("删除", 0.99)], [box_bot, ("删除", 0.98)]]
    ]
    MockPaddleOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "删除", 0.5, 0.9
    )

    assert found
    # box_bot 中心归一化 y ≈ 700/800 = 0.875
    assert y > 0.5


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_invalid_image(MockPaddleOCR):
    """base64 解码后无法用 cv2 解析时，应抛出 ValueError。"""
    mock_instance = MagicMock()
    MockPaddleOCR.return_value = mock_instance

    svc = OcrService()
    import pytest
    with pytest.raises(ValueError, match="Failed to decode image"):
        svc.click_by_text(
            base64.b64encode(b"not-an-image").decode(), "确认", 0.5, 0.5
        )
```

- [ ] **Step 3: 运行测试，确认失败（ocr_service.py 不存在）**

```bash
cd ~/sync-platform/sync-ocr
pytest tests/test_ocr_service.py -v 2>&1 | head -20
```

期望：`ModuleNotFoundError: No module named 'app.ocr_service'`

- [ ] **Step 4: 创建 ocr_service.py，只实现 zoom_in 相关函数（不含 OcrService）**

创建 `sync-ocr/app/ocr_service.py`：

```python
import base64
import math
from typing import Optional

import cv2
import numpy as np
from paddleocr import PaddleOCR


# ── zoom_in helpers ───────────────────────────────────────────────────────────

def _is_overlapping(box1: list, box2: list) -> bool:
    """判断两个轴对齐矩形框（[[x0,y0],[x1,y1],[x2,y2],[x3,y3]] 格式）是否重叠。"""
    min_x1 = min(p[0] for p in box1)
    max_x1 = max(p[0] for p in box1)
    min_y1 = min(p[1] for p in box1)
    max_y1 = max(p[1] for p in box1)

    min_x2 = min(p[0] for p in box2)
    max_x2 = max(p[0] for p in box2)
    min_y2 = min(p[1] for p in box2)
    max_y2 = max(p[1] for p in box2)

    return not (
        min_x1 >= max_x2 or min_x2 >= max_x1 or
        min_y1 >= max_y2 or min_y2 >= max_y1
    )


def _expand_box(box: list, expand_px: float) -> list:
    """将矩形框向四周外扩 expand_px 像素，返回 [[min_x,min_y],[max_x,min_y],[max_x,max_y],[min_x,max_y]]。"""
    min_x = min(p[0] for p in box) - expand_px
    max_x = max(p[0] for p in box) + expand_px
    min_y = min(p[1] for p in box) - expand_px
    max_y = max(p[1] for p in box) + expand_px
    return [[min_x, min_y], [max_x, min_y], [max_x, max_y], [min_x, max_y]]


def _center(box: list) -> tuple[float, float]:
    """返回矩形框的中心点 (cx, cy)。"""
    xs = [p[0] for p in box]
    ys = [p[1] for p in box]
    return sum(xs) / len(xs), sum(ys) / len(ys)


def zoom_in(
    boxes: list,
    max_expand: float = 10.0,
    min_expand: float = 1.0,
    step: float = 0.5,
) -> list:
    """
    对一组文字框执行热区扩展（来源：货拉拉 §3.2.3）。

    每个框尝试以 max_expand 外扩；若与其他框重叠，逐步减小扩展值
    直至不重叠或达到 min_expand。超过 1000 次迭代强制退出。

    返回：与入参等长的扩展后矩形框列表。
    """
    if len(boxes) <= 1:
        return [_expand_box(b, max_expand) for b in boxes]

    current_expand = [max_expand] * len(boxes)

    for _ in range(1000):
        expanded = [_expand_box(boxes[i], current_expand[i]) for i in range(len(boxes))]
        collision = False

        for i in range(len(expanded)):
            for j in range(i + 1, len(expanded)):
                if _is_overlapping(expanded[i], expanded[j]):
                    collision = True
                    if current_expand[i] > min_expand:
                        current_expand[i] = max(current_expand[i] - step, min_expand)
                    elif current_expand[j] > min_expand:
                        current_expand[j] = max(current_expand[j] - step, min_expand)
                    break
            if collision:
                break

        if not collision:
            break

    return [_expand_box(boxes[i], current_expand[i]) for i in range(len(boxes))]


# ── OcrService ────────────────────────────────────────────────────────────────

class OcrService:
    def __init__(self) -> None:
        self._ocr = PaddleOCR(use_angle_cls=True, lang="ch", use_gpu=False, show_log=False)

    def click_by_text(
        self,
        image_b64: str,
        text: str,
        hint_x: float,
        hint_y: float,
    ) -> tuple[bool, float, float]:
        """
        在 base64 图像中查找 text，返回 (found, x, y)。
        x/y 为归一化坐标（0~1）。多个匹配时返回距 hint 最近的那个。
        """
        # 解码图像
        image_bytes = base64.b64decode(image_b64)
        np_arr = np.frombuffer(image_bytes, np.uint8)
        image = cv2.imdecode(np_arr, cv2.IMREAD_COLOR)
        if image is None:
            raise ValueError("Failed to decode image")

        h, w = image.shape[:2]

        # OCR 识别
        result = self._ocr.ocr(image, cls=True)
        if not result or not result[0]:
            return False, 0.0, 0.0

        # 精确匹配过滤
        matched_boxes = [
            line[0]
            for line in result[0]
            if line[1][0] == text
        ]
        if not matched_boxes:
            return False, 0.0, 0.0

        # 热区扩展
        expanded = zoom_in(matched_boxes)

        # 计算各框中心（像素坐标）
        centers = [_center(box) for box in expanded]

        # 取距 hint 最近的框
        hint_px = (hint_x * w, hint_y * h)
        best_cx, best_cy = min(
            centers,
            key=lambda c: math.hypot(c[0] - hint_px[0], c[1] - hint_px[1]),
        )

        return True, best_cx / w, best_cy / h
```

- [ ] **Step 5: 运行 zoom_in 相关测试，确认通过**

```bash
cd ~/sync-platform/sync-ocr
pytest tests/test_ocr_service.py::test_zoom_in_single_box \
       tests/test_ocr_service.py::test_zoom_in_no_overlap \
       tests/test_ocr_service.py::test_zoom_in_with_overlap \
       -v
```

期望：3 个测试全部 PASS。

- [ ] **Step 6: 运行全部测试（含 OcrService mock 测试），确认通过**

```bash
cd ~/sync-platform/sync-ocr
pytest tests/ -v
```

期望：7 个测试全部 PASS。

- [ ] **Step 7: Commit**

```bash
cd ~/sync-platform
git add sync-ocr/app/ocr_service.py sync-ocr/tests/test_ocr_service.py
git commit -m "feat(ocr): implement OcrService with zoom_in algorithm and unit tests"
```

---

## Task 4: FastAPI main.py

**Files:**
- Create: `sync-ocr/app/main.py`

- [ ] **Step 1: 创建 main.py**

创建 `sync-ocr/app/main.py`：

```python
import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException, Request

from app.models import ClickRequest, ClickResponse
from app.ocr_service import OcrService

logger = logging.getLogger(__name__)


@asynccontextmanager
async def lifespan(app: FastAPI):
    logger.info("Initializing OCR model (first load may take 3-5s)...")
    app.state.ocr = OcrService()
    logger.info("OCR model ready")
    yield
    logger.info("OCR service shutting down")


app = FastAPI(title="sync-ocr", version="1.0.0", lifespan=lifespan)


@app.post("/ocr/click_by_text", response_model=ClickResponse)
async def click_by_text(body: ClickRequest, request: Request) -> ClickResponse:
    try:
        found, x, y = request.app.state.ocr.click_by_text(
            body.image, body.text, body.hint_x, body.hint_y
        )
        return ClickResponse(found=found, x=x, y=y)
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))
    except Exception as e:
        logger.error("OCR inference error: %s", e, exc_info=True)
        raise HTTPException(status_code=500, detail="OCR inference failed")
```

- [ ] **Step 2: 验证服务能启动（干跑，不连真实设备）**

```bash
cd ~/sync-platform/sync-ocr
uvicorn app.main:app --host 0.0.0.0 --port 8000 &
sleep 8
curl -s http://localhost:8000/docs | grep -o "sync-ocr"
```

期望输出：`sync-ocr`（FastAPI 自动生成 OpenAPI 文档）。

```bash
# 停掉测试进程
kill $(lsof -ti:8000)
```

- [ ] **Step 3: Commit**

```bash
cd ~/sync-platform
git add sync-ocr/app/main.py
git commit -m "feat(ocr): add FastAPI app with lifespan OcrService initialization"
```

---

## Task 5: 更新 Java 端（OcrProxyService + OcrController）

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/service/OcrProxyService.java`
- Modify: `sync-api/src/main/java/com/sync/api/controller/OcrController.java`

- [ ] **Step 1: 更新 OcrProxyService.java**

将 `sync-core/src/main/java/com/sync/core/service/OcrProxyService.java` 全文替换为：

```java
package com.sync.core.service;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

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
        try {
            Map<String, Object> request = Map.of(
                "image",  imageBase64,
                "text",   text,
                "hint_x", hintX,
                "hint_y", hintY
            );
            @SuppressWarnings("unchecked")
            Map<String, Object> response = restTemplate.postForObject(
                ocrServiceUrl + "/ocr/click_by_text", request, Map.class);

            if (response == null) return OcrClickResult.notFound();
            boolean found = Boolean.TRUE.equals(response.get("found"));
            if (!found) return OcrClickResult.notFound();

            Object xObj = response.get("x");
            Object yObj = response.get("y");
            if (xObj == null || yObj == null) {
                log.warn("OCR response missing coordinates");
                return OcrClickResult.notFound();
            }
            double x = ((Number) xObj).doubleValue();
            double y = ((Number) yObj).doubleValue();
            return OcrClickResult.found(x, y);
        } catch (Exception e) {
            log.error("OCR service call failed: {}", e.getMessage());
            return OcrClickResult.notFound();
        }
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
}
```

- [ ] **Step 2: 更新 OcrController.java**

将 `sync-api/src/main/java/com/sync/api/controller/OcrController.java` 全文替换为：

```java
package com.sync.api.controller;

import com.sync.core.service.OcrProxyService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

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

    @Data
    public static class ClickRequest {
        private String image;
        private String text;
        private double hintX;
        private double hintY;
    }
}
```

- [ ] **Step 3: 构建，确认无编译错误**

```bash
cd ~/sync-platform
mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q
```

期望：`BUILD SUCCESS`，无 ERROR 输出。

- [ ] **Step 4: Commit**

```bash
cd ~/sync-platform
git add sync-core/src/main/java/com/sync/core/service/OcrProxyService.java \
        sync-api/src/main/java/com/sync/api/controller/OcrController.java
git commit -m "feat(ocr): add hintX/hintY to OcrProxyService and OcrController"
```

---

## Task 6: 更新 DEV.md + 端到端冒烟测试

**Files:**
- Modify: `DEV.md`

- [ ] **Step 1: 在 DEV.md 的"五、启动前端"之前插入"五、启动 OCR 服务"**

在 `DEV.md` 中，将"## 五、启动前端"替换为：

```markdown
## 五、启动 OCR 服务

```bash
cd ~/sync-platform/sync-ocr

# 首次安装依赖（约 2~3 分钟）
pip install -r requirements.txt

# 启动（首次加载模型约 3~5s）
nohup bash start.sh > /tmp/sync-ocr.log 2>&1 &

# 验证
sleep 8
curl -s http://localhost:8000/docs | grep -o "sync-ocr"
# 期望输出：sync-ocr
```

停止：
```bash
kill $(lsof -ti:8000)
```

---

## 六、启动前端
```

- [ ] **Step 2: 冒烟测试（需要 sync-ocr 服务正在运行）**

```bash
# 确保服务运行中
curl -s http://localhost:8000/docs | grep -o "sync-ocr"

# 发送一张白色图像，查找不存在的文字
python3 -c "
import base64, json, urllib.request, numpy as np
import cv2

img = np.full((800, 400, 3), 255, dtype=np.uint8)
_, buf = cv2.imencode('.png', img)
b64 = base64.b64encode(buf).decode()

body = json.dumps({'image': b64, 'text': '不存在的文字', 'hint_x': 0.5, 'hint_y': 0.5}).encode()
req = urllib.request.Request(
    'http://localhost:8000/ocr/click_by_text',
    data=body,
    headers={'Content-Type': 'application/json'}
)
resp = json.loads(urllib.request.urlopen(req).read())
print(resp)
assert resp['found'] == False
print('smoke test passed')
"
```

期望输出：
```
{'found': False, 'x': 0.0, 'y': 0.0}
smoke test passed
```

- [ ] **Step 3: Commit**

```bash
cd ~/sync-platform
git add DEV.md
git commit -m "docs: add sync-ocr startup steps to DEV.md"
```

---

## 验收标准

- [ ] `pytest tests/ -v` 全部 7 个测试 PASS
- [ ] `mvn install ... -q` BUILD SUCCESS
- [ ] `curl http://localhost:8000/docs` 返回 OpenAPI 页面
- [ ] 冒烟测试：白色图像查找不存在文字，返回 `{"found": false, "x": 0.0, "y": 0.0}`

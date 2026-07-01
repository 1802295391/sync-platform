# OCR Service Design

**Date:** 2026-05-29
**Module:** `sync-ocr/`
**Purpose:** PaddleOCR FastAPI 服务，供 `OcrProxyService.java` 调用，在截图中定位目标文字并返回归一化点击坐标。

---

## 背景

多机同步控制时，不同手机因厂商 UI 定制、字号、屏幕密度差异，相同元素在各设备上的位置不同。归一化坐标无法解决元素位置漂移问题。OCR 服务通过识别文字位置，在各从机画面中找到相同文字，实现精准跨设备点击。

---

## API 契约

### POST `/ocr/click_by_text`

**Request:**
```json
{
  "image":  "<base64 编码的 PNG 或 JPEG>",
  "text":   "确认",
  "hint_x": 0.45,
  "hint_y": 0.32
}
```

- `image`：完整帧截图，base64 编码
- `text`：目标文字，精确匹配
- `hint_x` / `hint_y`：主控点击位置（归一化 0~1），用于多个同名文字时选最近的

**Response（找到）：**
```json
{ "found": true, "x": 0.44, "y": 0.31 }
```

**Response（未找到）：**
```json
{ "found": false, "x": 0.0, "y": 0.0 }
```

坐标为文字框中心点相对图像宽高的归一化值（0~1）。

### Java 端变更

`OcrProxyService.java` 的请求 map 增加 `hint_x` / `hint_y` 字段，方法签名改为：
```java
public OcrClickResult clickByText(String imageBase64, String text, double hintX, double hintY)
```

---

## 目录结构

```
sync-ocr/
├── app/
│   ├── main.py          # FastAPI 入口，lifespan 初始化，路由注册
│   ├── ocr_service.py   # OcrService：模型加载、click_by_text、zoom_in
│   └── models.py        # Pydantic：ClickRequest / ClickResponse
├── tests/
│   └── test_ocr_service.py
├── requirements.txt
├── start.sh
└── README.md
```

---

## OCR 处理流程

```
base64 → numpy image (cv2.imdecode)
    ↓
PaddleOCR.ocr(image)
    → 每条结果：([[x0,y0],[x1,y1],[x2,y2],[x3,y3]], (text, confidence))
    ↓
精确匹配过滤：保留 recognized_text == request.text 的结果
    ↓
无匹配 → found=false
    ↓
zoom_in：对匹配框执行热区扩展（最大 10px，相邻框动态收缩至不重叠）
    ↓
计算各框中心点 (cx, cy)（像素坐标）
    ↓
多框时取距 (hint_x * W, hint_y * H) 欧氏距离最近的框
    ↓
归一化：x = cx / W，y = cy / H
    ↓
返回 found=true + (x, y)
```

---

## 模块职责

| 文件 | 职责 | 不包含 |
|------|------|--------|
| `models.py` | Pydantic 请求/响应模型定义 | 业务逻辑 |
| `ocr_service.py` | OCR 识别、文字匹配、热区扩展、坐标计算 | HTTP 层 |
| `main.py` | HTTP 路由、请求解析、调用 service | 识别逻辑 |

`OcrService` 在 FastAPI `lifespan` 中初始化一次，通过 `app.state.ocr` 注入路由（单例复用，避免每次请求重载模型）。

---

## 热区扩展算法（zoom_in）

来源：货拉拉文章 §3.2.3，防止用户点击文字框边缘时偏离目标。

```python
# 核心参数
max_expand_pixels = 10   # 最大外扩像素
min_expand_pixels = 1    # 最小外扩像素（保留一定热区）
step = 0.5               # 每次收缩步长

# 逻辑
对每个框尝试以 max_expand_pixels 外扩；
若与任意其他框重叠，逐步减小扩展值（步长 0.5px），直至不重叠或达到 min_expand_pixels；
超过 1000 次迭代强制退出。
```

返回值：扩展后各框的 [[min_x, min_y], [max_x, min_y], [max_x, max_y], [min_x, max_y]]。

---

## 错误处理

| 场景 | 行为 |
|------|------|
| base64 解码失败 | HTTP 400，message 说明原因 |
| OCR 模型推理异常 | HTTP 500，日志记录，不暴露内部堆栈 |
| 无文字匹配 | HTTP 200，`found: false`（正常业务结果） |
| PaddleOCR 启动失败 | 服务拒绝启动，stderr 打印原因 |

---

## 测试

`tests/test_ocr_service.py`，使用 pytest + unittest.mock，不依赖真实模型：

- `test_zoom_in_no_overlap`：两个不相邻的框，扩展到最大 10px 不收缩
- `test_zoom_in_with_overlap`：两个相邻框，动态收缩至不重叠
- `test_click_by_text_not_found`：mock PaddleOCR 返回空列表，验证 `found=false`
- `test_click_by_text_single_match`：mock 返回单个匹配，验证坐标归一化正确
- `test_click_by_text_multi_match_nearest`：mock 返回两个匹配，验证返回最近 hint 的那个

---

## 依赖

```
# requirements.txt
paddlepaddle==2.6.2       # CPU 版，Mac ARM 兼容
paddleocr==2.7.3
fastapi==0.115.0
uvicorn[standard]==0.30.0
opencv-python-headless==4.10.0.84
numpy<2.0                 # PaddleOCR 2.x 不兼容 numpy 2.x
```

---

## 启动

```bash
cd ~/sync-platform/sync-ocr
pip install -r requirements.txt   # 首次约 2~3 分钟
bash start.sh                     # uvicorn app.main:app --host 0.0.0.0 --port 8000
```

冷启动（首次加载模型）约 3~5s，之后每次请求约 500ms~1s（Mac CPU）。

`DEV.md` 中补充此启动步骤。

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

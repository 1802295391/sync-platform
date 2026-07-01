import base64
import math
from unittest.mock import MagicMock, patch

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
# PaddleOCR ocr() 返回: [[(box, [text, confidence]), ...]]
# box 格式: [[x1,y1],[x2,y1],[x2,y2],[x1,y2]]


def _paddle_result(items):
    """将 [(box, text, conf)] 转成 PaddleOCR 3.6 predict() 输出格式。"""
    import numpy as np
    polys  = [np.array(box, dtype=np.int16) for box, _, __ in items]
    texts  = [text  for _, text,  __ in items]
    scores = [conf  for _, __, conf in items]
    return [{"rec_polys": polys, "rec_texts": texts, "rec_scores": scores}]


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_not_found(MockOCR):
    """OCR 返回空结果时，click_by_text 应返回 found=False。"""
    mock_instance = MagicMock()
    mock_instance.predict.return_value = [{"rec_polys": [], "rec_texts": [], "rec_scores": []}]
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "确认", 0.5, 0.5
    )

    assert not found
    assert x == 0.0
    assert y == 0.0


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_single_match(MockOCR):
    """单个匹配框时，命中点被 clamp 进文字框且通过距离门限。"""
    # 图像 400×800；框中心归一化 = (150/400, 115/800) = (0.375, 0.14375)
    # hint 设在框中心，hint_in_region 落在框内 → clamp 后即为该点
    # 还原: x=(150/1.0+0)/400=0.375, y=(115/1.0+0)/800=0.14375，距 hint=0 通过门限
    mock_instance = MagicMock()
    box = [[100, 100], [200, 100], [200, 130], [100, 130]]
    mock_instance.predict.return_value = _paddle_result([(box, "确认", 0.99)])
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "确认", 0.375, 0.14375
    )

    assert found
    assert abs(x - 0.375) < 0.01
    assert abs(y - 0.14375) < 0.01


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_multi_match_nearest(MockOCR):
    """多个同名文字时，返回距 hint 最近的那个。"""
    # 图像 400×800；hint=(0.5, 0.9) → 裁剪 [400:800, 40:360]，offset=(40,400)，scale=1.0
    # hint_in_region = ((0.5*400-40)*1, (0.9*800-400)*1) = (160, 320)
    # box_top（裁剪坐标）中心 (150, 25)，dist≈295
    # box_bot（裁剪坐标）中心 (150, 315)，dist≈11 → 应返回 box_bot
    # box_bot 还原: y=(315/1.0+400)/800=0.894 > 0.5
    mock_instance = MagicMock()
    box_top = [[100, 10], [200, 10], [200, 40], [100, 40]]
    box_bot = [[100, 300], [200, 300], [200, 330], [100, 330]]
    mock_instance.predict.return_value = _paddle_result([
        (box_top, "删除", 0.99),
        (box_bot, "删除", 0.98),
    ])
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "删除", 0.5, 0.9
    )

    assert found
    # box_bot 还原后 y ≈ 715/800 ≈ 0.894
    assert y > 0.5


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_fuzzy_match(MockOCR):
    """OCR 识别出现1个字符差异时，仍应命中（模糊匹配）。"""
    # "MSDK事件上报-单条" 共10字符，threshold=max(10//6,0)=1
    # OCR 返回 "MSDK事件上报一单条"（'-' 被识别成 '一'，编辑距离=1），应命中
    # hint 设在框中心 (0.375, 0.14375)，确保通过距离门限
    mock_instance = MagicMock()
    box = [[100, 100], [200, 100], [200, 130], [100, 130]]
    mock_instance.predict.return_value = _paddle_result([(box, "MSDK事件上报一单条", 0.92)])
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "MSDK事件上报-单条", 0.375, 0.14375
    )

    assert found


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_fuzzy_no_match_too_far(MockOCR):
    """编辑距离超过阈值时，不应误命中。"""
    # "确认" 共2字符，threshold=max(1,2//6)=1
    # OCR 返回 "取消"（编辑距离=2），不应命中
    mock_instance = MagicMock()
    box = [[100, 100], [200, 100], [200, 130], [100, 130]]
    mock_instance.predict.return_value = _paddle_result([(box, "取消", 0.99)])
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, x, y = svc.click_by_text(
        _encode_white_image(400, 800), "确认", 0.0, 0.0
    )

    assert not found


@patch("app.ocr_service.PaddleOCR")
def test_click_by_text_invalid_image(MockOCR):
    """base64 解码后无法用 cv2 解析时，应抛出 ValueError。"""
    mock_instance = MagicMock()
    MockOCR.return_value = mock_instance

    svc = OcrService()
    import pytest
    with pytest.raises(ValueError, match="Failed to decode image"):
        svc.click_by_text(
            base64.b64encode(b"not-an-image").decode(), "确认", 0.5, 0.5
        )


# ── nearest_text tests ────────────────────────────────────────────────────────

@patch("app.ocr_service.PaddleOCR")
def test_nearest_text_empty(MockOCR):
    """OCR 返回空结果时，nearest_text 应返回 found=False。"""
    mock_instance = MagicMock()
    mock_instance.predict.return_value = [{"rec_polys": [], "rec_texts": [], "rec_scores": []}]
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, text, x, y = svc.nearest_text(_encode_white_image(400, 800), 0.5, 0.5)

    assert not found
    assert text == ""
    assert x == 0.0
    assert y == 0.0


@patch("app.ocr_service.PaddleOCR")
def test_nearest_text_single_result(MockOCR):
    """单个 OCR 结果时，若在阈值距离内，返回该文字和中心坐标。"""
    # 图像 400×800；hint=(0.5, 0.5) → 裁剪 [80:720, 40:360]，offset=(40,80)，scale=1.0
    # 框放在 hint 正中心的裁剪坐标：full(200,400) → region(160,320)
    # 还原: x=(160+40)/400=0.5，y=(320+80)/800=0.5，距离=0 < 0.12 ✓
    mock_instance = MagicMock()
    box = [[140, 305], [180, 305], [180, 335], [140, 335]]  # region center=(160,320)
    mock_instance.predict.return_value = _paddle_result([(box, "设置", 0.97)])
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, text, x, y = svc.nearest_text(_encode_white_image(400, 800), 0.5, 0.5)

    assert found
    assert text == "设置"
    assert abs(x - 0.5) < 0.01
    assert abs(y - 0.5) < 0.01


@patch("app.ocr_service.PaddleOCR")
def test_nearest_text_too_far_returns_not_found(MockOCR):
    """最近文字距 hint 超过阈值时（如点击图标），应返回 found=False。"""
    # 图像 400×800；hint=(0.05, 0.05) → 模拟点击左上角 "<" 返回按钮
    # 裁剪 [0:360, 0:180]，offset=(0,0)，scale=1.0
    # 最近文字在 region(120,40) → full_norm (0.3, 0.05)，距 hint(0.05,0.05)=0.25 > 0.12
    mock_instance = MagicMock()
    box = [[110, 30], [130, 30], [130, 50], [110, 50]]  # region center=(120,40)
    mock_instance.predict.return_value = _paddle_result([(box, "获取", 0.95)])
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, text, x, y = svc.nearest_text(_encode_white_image(400, 800), 0.05, 0.05)

    assert not found
    assert text == ""


@patch("app.ocr_service.PaddleOCR")
def test_nearest_text_picks_closest(MockOCR):
    """多个文字时，返回距 hint 最近的那个。"""
    # 图像 400×800；hint=(0.5, 0.9) → 裁剪 [400:800, 40:360]，offset=(40,400)，scale=1.0
    # hint_in_region = ((0.5*400-40)*1, (0.9*800-400)*1) = (160, 320)
    # box_top（裁剪坐标）中心 (150, 25)，dist≈295
    # box_bot（裁剪坐标）中心 (150, 315)，dist≈11 → 应返回 box_bot（"确认"）
    # box_bot 还原: y=(315+400)/800=0.894 > 0.5
    mock_instance = MagicMock()
    box_top = [[100, 10], [200, 10], [200, 40], [100, 40]]
    box_bot = [[100, 300], [200, 300], [200, 330], [100, 330]]
    mock_instance.predict.return_value = _paddle_result([
        (box_top, "标题", 0.99),
        (box_bot, "确认", 0.98),
    ])
    MockOCR.return_value = mock_instance

    svc = OcrService()
    found, text, x, y = svc.nearest_text(_encode_white_image(400, 800), 0.5, 0.9)

    assert found
    assert text == "确认"
    assert y > 0.5

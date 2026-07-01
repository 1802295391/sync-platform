from typing import List

from pydantic import BaseModel


class ClickRequest(BaseModel):
    image: str      # base64 编码的 PNG 或 JPEG
    text: str       # 目标文字，精确匹配
    hint_x: float   # 主控点击位置归一化 x（0~1），多个匹配时取最近
    hint_y: float   # 主控点击位置归一化 y（0~1）
    # ── 可选调参：回放重试逐级放宽用，默认值保持原有行为 ──
    full_image: bool = False         # 全图 OCR（否则仅裁剪 hint 周围）
    edit_dist_floor: int = 0         # 编辑距离下限，最终阈值 = max(len//6, floor)
    min_confidence: float = 0.0      # 丢弃低于此置信度的识别框
    max_hint_dist: float = 0.12      # 命中点离 hint 的最大归一化距离
    substring_fallback: bool = False # 整行包含目标文字也算命中
    unique_accept: bool = False      # 全图唯一命中时直接采纳，跳过距离门限


class ClickResponse(BaseModel):
    found: bool
    x: float
    y: float


class NearestTextRequest(BaseModel):
    image: str      # base64 编码的 PNG 或 JPEG
    hint_x: float   # 点击位置归一化 x（0~1）
    hint_y: float   # 点击位置归一化 y（0~1）


class NearestTextResponse(BaseModel):
    found: bool
    text: str       # 识别到的最近文字
    x: float        # 文字中心归一化坐标
    y: float


class ScanAllRequest(BaseModel):
    image: str      # base64 编码的 PNG 或 JPEG


class OcrItem(BaseModel):
    text: str
    x: float        # 归一化坐标 0~1
    y: float


class ScanAllResponse(BaseModel):
    items: List[OcrItem]


class FindTemplateRequest(BaseModel):
    image: str      # base64 full screenshot
    template: str   # base64 template (cropped icon/widget)


class FindTemplateResponse(BaseModel):
    found: bool
    x: float        # normalized center x (0~1)
    y: float        # normalized center y (0~1)
    score: float    # match confidence 0~1

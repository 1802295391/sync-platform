import base64
import logging
import math
import queue
import threading
import time
from typing import Any, Callable

import cv2
import numpy as np
from paddleocr import PaddleOCR

logger = logging.getLogger(__name__)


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


def _center(box: list) -> tuple:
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


def _normalize_text(s: str) -> str:
    """
    文本归一化，降低 OCR 偶发差异导致的匹配失败：
      - 全角字符转半角（含全角空格）
      - 去除所有空白字符
      - 统一为小写
    """
    if not s:
        return ""
    out = []
    for ch in s:
        code = ord(ch)
        if code == 0x3000:            # 全角空格 → 半角空格
            code = 0x20
        elif 0xFF01 <= code <= 0xFF5E:  # 全角 ASCII → 半角
            code -= 0xFEE0
        out.append(chr(code))
    return "".join("".join(out).split()).lower()


def _edit_dist(a: str, b: str) -> int:
    """计算两个字符串的编辑距离（Levenshtein）。"""
    m, n = len(a), len(b)
    dp = list(range(n + 1))
    for i in range(1, m + 1):
        prev = dp[0]
        dp[0] = i
        for j in range(1, n + 1):
            tmp = dp[j]
            dp[j] = prev if a[i - 1] == b[j - 1] else 1 + min(prev, dp[j], dp[j - 1])
            prev = tmp
    return dp[n]


# ── OcrService ────────────────────────────────────────────────────────────────

# OCR 前将送入区域的最长边限制到此像素数，减少推理时间
# nearest_text / click_by_text 已裁剪局部区域，1080 足够
_MAX_OCR_DIM = 1080
# scan_all 全图缩放上限。后台执行不阻塞 tap，用高分辨率保证缓存坐标精度
# 1312x2848 → 2400 上限：scale=0.84，精度损失仅 16%（原 1600 上限损失 44%）
_MAX_SCAN_DIM = 2400

# 裁剪区域半径（相对于全图尺寸的比例）
_CROP_PAD = 0.4

# nearest_text 最大命中距离（归一化，超过此距离视为"点的是图标而非文字"）
# 0.12 ≈ 1312px 宽屏上约 157px，足以覆盖紧邻 icon 的文字标签，同时过滤掉远处的标题
_MAX_HINT_DIST = 0.12


class OcrService:
    """
    OCR 服务，内部使用优先级队列序列化 PaddleOCR 推理请求。

    优先级：
      0 = tap 请求（nearest_text / click_by_text）——高优先级，必须尽快返回
      10 = 缓存预热（scan_all）——低优先级，后台任务
    
    单一 PaddleOCR 实例 + 优先级工作线程 = 内存友好 + tap 永不等缓存。
    """

    def __init__(self) -> None:
        # ── 强制 ONNX Runtime 走 CoreML (Apple Neural Engine) ──────────────
        self._patch_onnx_for_coreml()

        self._ocr = PaddleOCR(use_angle_cls=False, lang="ch", engine="onnxruntime")

        # ── Priority worker ──────────────────────────────────────────────
        self._task_queue: queue.PriorityQueue[
            tuple[int, int, Callable, tuple, threading.Event]
        ] = queue.PriorityQueue()
        self._task_counter = 0
        self._counter_lock = threading.Lock()
        self._worker = threading.Thread(target=self._worker_loop, daemon=True)
        self._worker.start()

    def _next_id(self) -> int:
        with self._counter_lock:
            tid = self._task_counter
            self._task_counter += 1
            return tid

    @staticmethod
    def _patch_onnx_for_coreml() -> None:
        """
        Monkey-patch PaddleX 的 ONNX Runtime runner，在 macOS 上优先使用
        CoreMLExecutionProvider (Apple Neural Engine) 代替 CPUExecutionProvider。
        """
        import sys
        if sys.platform != "darwin":
            return
        try:
            import onnxruntime as ort
            if "CoreMLExecutionProvider" not in ort.get_available_providers():
                return
        except ImportError:
            return
        from paddlex.inference.models.runners.onnxruntime_runner import ONNXRuntimeRunner

        _orig = ONNXRuntimeRunner._default_providers

        def _patched(self):
            device_type = (self._config.get("device_type") or "cpu").lower()
            if device_type == "cpu":
                return (
                    ["CoreMLExecutionProvider", "CPUExecutionProvider"],
                    [{}, {}],
                )
            return _orig(self)

        ONNXRuntimeRunner._default_providers = _patched
        logger.info("ONNX Runtime patched: CoreMLExecutionProvider enabled")

    def _worker_loop(self) -> None:
        while True:
            priority, tid, func, args, done = self._task_queue.get()
            try:
                result = func(*args)
                self._task_queue.task_done()
                done.result = result  # type: ignore[attr-defined]
            except Exception as exc:
                self._task_queue.task_done()
                done.exception = exc  # type: ignore[attr-defined]
            done.set()

    def _submit(self, priority: int, func: Callable, *args: Any) -> Any:
        """提交一个 OCR 任务到优先级队列，阻塞等待结果。"""
        done = threading.Event()
        tid = self._next_id()
        self._task_queue.put((priority, tid, func, args, done))
        done.wait()
        exc = getattr(done, "exception", None)
        if exc is not None:
            raise exc
        return getattr(done, "result", None)

    # ── helpers ───────────────────────────────────────────────────────────────

    @staticmethod
    def _parse_results(raw) -> list:
        """
        将 PaddleOCR 3.6+ 输出归一化为 [(box, text, confidence), ...] 格式。

        PaddleOCR 3.6 predict() 返回:
          [{"rec_texts": [...], "rec_scores": [...], "rec_polys": [ndarray, ...]}]
        box 格式: [[x0,y0],[x1,y1],[x2,y2],[x3,y3]] (与旧代码一致)
        """
        if not raw or not raw[0]:
            return []
        page = raw[0]
        texts  = page.get("rec_texts",  [])
        scores = page.get("rec_scores", [])
        polys  = page.get("rec_polys",  [])
        return [(poly.tolist(), text, score)
                for poly, text, score in zip(polys, texts, scores)]

    @staticmethod
    def _decode(image_b64: str) -> np.ndarray:
        image_bytes = base64.b64decode(image_b64)
        np_arr = np.frombuffer(image_bytes, np.uint8)
        image = cv2.imdecode(np_arr, cv2.IMREAD_COLOR)
        if image is None:
            raise ValueError("Failed to decode image")
        return image

    @staticmethod
    def _prepare_region(
        image: np.ndarray,
        hint_x: float,
        hint_y: float,
        pad: float = _CROP_PAD,
    ) -> tuple:
        """
        以 hint 为中心裁剪 ±pad 的矩形区域，再缩放使最长边 ≤ _MAX_OCR_DIM。

        返回 (region, offset_x, offset_y, scale, full_w, full_h)：
          - region     : 送入 OCR 的 numpy 图像
          - offset_x/y : 裁剪框左上角在全图中的像素坐标
          - scale      : 裁剪后再缩放的比例（≤1.0）
          - full_w/h   : 全图宽高，用于最终归一化

        坐标还原公式：
          full_px = region_px / scale + offset
          norm    = full_px / full_dim
        """
        h, w = image.shape[:2]

        x1 = int(max(0.0, (hint_x - pad) * w))
        x2 = int(min(float(w), (hint_x + pad) * w))
        y1 = int(max(0.0, (hint_y - pad) * h))
        y2 = int(min(float(h), (hint_y + pad) * h))

        region = image[y1:y2, x1:x2]
        rh, rw = region.shape[:2]

        longest = max(rh, rw)
        if longest <= _MAX_OCR_DIM:
            return region, x1, y1, 1.0, w, h

        scale = _MAX_OCR_DIM / longest
        region = cv2.resize(
            region, (int(rw * scale), int(rh * scale)),
            interpolation=cv2.INTER_AREA,
        )
        return region, x1, y1, scale, w, h

    @staticmethod
    def _prepare_full(image: np.ndarray) -> tuple:
        """
        全图模式：不裁剪，仅在超过 _MAX_SCAN_DIM 时整体缩放。
        返回与 _prepare_region 相同的 (region, ox, oy, scale, full_w, full_h)，
        其中 ox/oy 恒为 0，坐标还原公式完全复用。
        """
        h, w = image.shape[:2]
        longest = max(h, w)
        if longest > _MAX_SCAN_DIM:
            scale = _MAX_SCAN_DIM / longest
            region = cv2.resize(
                image, (int(w * scale), int(h * scale)),
                interpolation=cv2.INTER_AREA,
            )
        else:
            region, scale = image, 1.0
        return region, 0, 0, scale, w, h

    # ── public API ────────────────────────────────────────────────────────────

    def click_by_text(
        self,
        image_b64: str,
        text: str,
        hint_x: float,
        hint_y: float,
        full_image: bool = False,
        edit_dist_floor: int = 0,
        min_confidence: float = 0.0,
        max_hint_dist: float = _MAX_HINT_DIST,
        substring_fallback: bool = False,
        unique_accept: bool = False,
    ) -> tuple:
        """
        在 base64 图像中查找 text，返回 (found, x, y)，x/y 为归一化坐标（0~1）。

        可调参数（用于回放重试逐级放宽）：
          full_image         : True 则全图 OCR，False 仅 OCR hint 周围裁剪区
          edit_dist_floor    : 编辑距离下限，最终阈值 = max(len//6, floor)
          min_confidence     : 丢弃低于此置信度的识别框
          max_hint_dist      : 命中点离 hint 的最大归一化距离，超出视为误匹配
          substring_fallback : True 则"整行包含目标文字"也算命中
          unique_accept      : True 且全图唯一命中时，直接采纳并跳过距离门限
        """
        t0 = time.time()
        image = self._decode(image_b64)
        t_decode = time.time()
        if full_image:
            region, ox, oy, scale, fw, fh = self._prepare_full(image)
        else:
            region, ox, oy, scale, fw, fh = self._prepare_region(image, hint_x, hint_y)
        t_prepare = time.time()

        results = self._parse_results(self._submit(0, self._ocr.predict, region))
        t_predict = time.time()
        if not results:
            return False, 0.0, 0.0

        norm_target = _normalize_text(text)
        threshold = max(len(norm_target) // 6, edit_dist_floor)

        matched_boxes = []
        for box, t, score in results:
            if score < min_confidence:
                continue
            nt = _normalize_text(t)
            hit = _edit_dist(nt, norm_target) <= threshold
            if not hit and substring_fallback and norm_target:
                hit = norm_target in nt
            if hit:
                matched_boxes.append(box)

        if not matched_boxes:
            return False, 0.0, 0.0

        # hint 转成 region 坐标系做距离比较
        hint_in_region = ((hint_x * fw - ox) * scale, (hint_y * fh - oy) * scale)

        # 唯一性优先：全图只匹配到一个候选时直接采纳，距离门限失效
        if unique_accept and len(matched_boxes) == 1:
            best_idx = 0
            gate = float("inf")
        else:
            expanded = zoom_in(matched_boxes)
            centers = [_center(box) for box in expanded]
            best_idx = min(
                range(len(centers)),
                key=lambda i: math.hypot(centers[i][0] - hint_in_region[0],
                                         centers[i][1] - hint_in_region[1]),
            )
            gate = max_hint_dist

        # 用原始框（未扩展）的 AABB 把 hint clamp 进去，
        # 使点击坐标尽量贴近录制时的 hint，同时保证落在文字框内
        raw_box = matched_boxes[best_idx]
        pts = [pt for pt in raw_box]          # [[x,y], [x,y], [x,y], [x,y]]
        bx_min = min(p[0] for p in pts)
        bx_max = max(p[0] for p in pts)
        by_min = min(p[1] for p in pts)
        by_max = max(p[1] for p in pts)

        click_cx = max(bx_min, min(bx_max, hint_in_region[0]))
        click_cy = max(by_min, min(by_max, hint_in_region[1]))

        # 还原到全图归一化坐标
        rx = (click_cx / scale + ox) / fw
        ry = (click_cy / scale + oy) / fh

        # 距离过滤：结果离 hint 超过阈值，说明找到了错误的文字实例
        if math.hypot(rx - hint_x, ry - hint_y) > gate:
            logger.info("click_by_text text='%s' found=false reason=dist (%.0fms decode=%.0f prepare=%.0f predict=%.0f post=%.0f)",
                        text, (time.time()-t0)*1000, (t_decode-t0)*1000, (t_prepare-t_decode)*1000,
                        (t_predict-t_prepare)*1000, (time.time()-t_predict)*1000)
            return False, 0.0, 0.0

        logger.info("click_by_text text='%s' found=true x=%.3f y=%.3f (%.0fms decode=%.0f prepare=%.0f predict=%.0f post=%.0f)",
                    text, rx, ry, (time.time()-t0)*1000, (t_decode-t0)*1000, (t_prepare-t_decode)*1000,
                    (t_predict-t_prepare)*1000, (time.time()-t_predict)*1000)
        return True, rx, ry

    def nearest_text(
        self,
        image_b64: str,
        hint_x: float,
        hint_y: float,
    ) -> tuple:
        """
        在 base64 图像中找离 hint 最近的文字，返回 (found, text, x, y)。
        x/y 为归一化坐标（0~1）。
        """
        t0 = time.time()
        image = self._decode(image_b64)
        t_decode = time.time()
        region, ox, oy, scale, fw, fh = self._prepare_region(image, hint_x, hint_y)
        t_prepare = time.time()

        results = self._parse_results(self._submit(0, self._ocr.predict, region))
        t_predict = time.time()
        if not results:
            return False, "", 0.0, 0.0

        # hint 转成 region 坐标系做距离比较
        hint_in_region = ((hint_x * fw - ox) * scale, (hint_y * fh - oy) * scale)
        best_box, best_text, best_cx, best_cy = None, "", 0.0, 0.0
        best_dist = float("inf")

        for box, text, _ in results:
            cx, cy = _center(box)
            dist = math.hypot(cx - hint_in_region[0], cy - hint_in_region[1])
            if dist < best_dist:
                best_dist = dist
                best_box = box
                best_text = text
                best_cx, best_cy = cx, cy

        if best_box is None:
            return False, "", 0.0, 0.0

        # 还原到全图归一化坐标
        x_norm = (best_cx / scale + ox) / fw
        y_norm = (best_cy / scale + oy) / fh

        # 距离过滤：最近文字离 hint 超过阈值，说明点的是图标/空白区域而非文字
        if math.hypot(x_norm - hint_x, y_norm - hint_y) > _MAX_HINT_DIST:
            logger.info("nearest_text found=false reason=dist (%.0fms decode=%.0f prepare=%.0f predict=%.0f post=%.0f)",
                        (time.time()-t0)*1000, (t_decode-t0)*1000, (t_prepare-t_decode)*1000,
                        (t_predict-t_prepare)*1000, (time.time()-t_predict)*1000)
            return False, "", 0.0, 0.0

        logger.info("nearest_text text='%s' x=%.3f y=%.3f (%.0fms decode=%.0f prepare=%.0f predict=%.0f post=%.0f)",
                    best_text, x_norm, y_norm, (time.time()-t0)*1000, (t_decode-t0)*1000,
                    (t_prepare-t_decode)*1000, (t_predict-t_prepare)*1000, (time.time()-t_predict)*1000)
        return True, best_text, x_norm, y_norm

    def scan_all(self, image_b64: str) -> list:
        """
        全图 OCR，返回所有识别到的文字及归一化坐标列表 [(text, x, y)]。
        用于从机预扫描缓存：不知道用户下次点哪里，所以扫整张图。
        """
        t0 = time.time()
        image = self._decode(image_b64)
        t_decode = time.time()
        h, w = image.shape[:2]

        # 全图仅缩放，不裁剪
        longest = max(h, w)
        if longest > _MAX_SCAN_DIM:
            scale = _MAX_SCAN_DIM / longest
            small = cv2.resize(image, (int(w * scale), int(h * scale)),
                               interpolation=cv2.INTER_AREA)
        else:
            small = image
        sh, sw = small.shape[:2]
        t_prepare = time.time()

        results = self._parse_results(self._submit(10, self._ocr.predict, small))
        t_predict = time.time()
        items = []
        for box, text, _ in results:
            cx, cy = _center(box)
            items.append((text, cx / sw, cy / sh))
        logger.info("scan_all items=%d (%.0fms decode=%.0f prepare=%.0f predict=%.0f post=%.0f)",
                    len(items), (time.time()-t0)*1000, (t_decode-t0)*1000, (t_prepare-t_decode)*1000,
                    (t_predict-t_prepare)*1000, (time.time()-t_predict)*1000)
        return items

    def find_template(self, image_b64: str, template_b64: str) -> tuple:
        """
        使用 SIFT + FLANN 特征匹配在全图中定位模板图像，返回 (found, x, y, score)。
        x/y 为归一化坐标（0~1），score 为 good_matches / total_kp 比率。
        至少需要 4 个 good_matches 才认为成功（单应矩阵需要 4 点）。
        """
        image = self._decode(image_b64)
        template = self._decode(template_b64)

        h, w = image.shape[:2]
        th, tw = template.shape[:2]

        sift = cv2.SIFT_create()
        kp1, des1 = sift.detectAndCompute(template, None)
        kp2, des2 = sift.detectAndCompute(image, None)

        if des1 is None or des2 is None or len(kp1) < 4 or len(kp2) < 4:
            return False, 0.0, 0.0, 0.0

        index_params = dict(algorithm=1, trees=5)   # FLANN_INDEX_KDTREE=1
        search_params = dict(checks=50)
        flann = cv2.FlannBasedMatcher(index_params, search_params)
        matches = flann.knnMatch(des1, des2, k=2)

        # Lowe's ratio test
        good = [m for m, n in matches if m.distance < 0.7 * n.distance]
        if len(good) < 4:
            return False, 0.0, 0.0, 0.0

        score = len(good) / max(len(kp1), 1)

        # Estimate template center in full image via homography
        src_pts = np.float32([kp1[m.queryIdx].pt for m in good]).reshape(-1, 1, 2)
        dst_pts = np.float32([kp2[m.trainIdx].pt for m in good]).reshape(-1, 1, 2)
        M, mask = cv2.findHomography(src_pts, dst_pts, cv2.RANSAC, 5.0)
        if M is None:
            return False, 0.0, 0.0, 0.0

        # Project template center into full image
        cx_tpl = tw / 2.0
        cy_tpl = th / 2.0
        pt = np.float32([[cx_tpl, cy_tpl]]).reshape(-1, 1, 2)
        dst = cv2.perspectiveTransform(pt, M)
        cx, cy = dst[0][0]

        x_norm = float(cx) / w
        y_norm = float(cy) / h

        # Reject out-of-bounds
        if not (0.0 <= x_norm <= 1.0 and 0.0 <= y_norm <= 1.0):
            return False, 0.0, 0.0, 0.0

        return True, x_norm, y_norm, float(score)

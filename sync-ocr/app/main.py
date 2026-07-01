import logging
import time
from contextlib import asynccontextmanager
from typing import Optional

from fastapi import FastAPI, HTTPException

from app.models import (ClickRequest, ClickResponse, NearestTextRequest, NearestTextResponse,
                        ScanAllRequest, ScanAllResponse, OcrItem,
                        FindTemplateRequest, FindTemplateResponse)
from app.ocr_service import OcrService

logger = logging.getLogger(__name__)

_ocr: Optional[OcrService] = None


@asynccontextmanager
async def lifespan(app: FastAPI):
    global _ocr
    logger.info("Initializing OCR model (with priority queue worker)...")
    _ocr = OcrService()
    logger.info("OCR model ready — tap requests (priority 0) take precedence over cache refresh (priority 10)")
    yield
    logger.info("OCR service shutting down")


app = FastAPI(title="sync-ocr", version="1.0.0", lifespan=lifespan)


@app.post("/ocr/click_by_text", response_model=ClickResponse)
def click_by_text(body: ClickRequest) -> ClickResponse:
    """Find text in a base64 image and return normalized click coordinates."""
    t0 = time.time()
    try:
        found, x, y = _ocr.click_by_text(
            body.image, body.text, body.hint_x, body.hint_y,
            full_image=body.full_image,
            edit_dist_floor=body.edit_dist_floor,
            min_confidence=body.min_confidence,
            max_hint_dist=body.max_hint_dist,
            substring_fallback=body.substring_fallback,
            unique_accept=body.unique_accept,
        )
        elapsed = int((time.time() - t0) * 1000)
        logger.info("click_by_text text='%s' found=%s elapsed=%dms", body.text, found, elapsed)
        return ClickResponse(found=found, x=x, y=y)
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))
    except Exception as e:
        logger.error("OCR inference error: %s elapsed=%dms", e, int((time.time() - t0) * 1000), exc_info=True)
        raise HTTPException(status_code=500, detail="OCR inference failed")


@app.post("/ocr/nearest_text", response_model=NearestTextResponse)
def nearest_text(body: NearestTextRequest) -> NearestTextResponse:
    """Find the text closest to hint coordinates in a base64 image."""
    t0 = time.time()
    try:
        found, text, x, y = _ocr.nearest_text(body.image, body.hint_x, body.hint_y)
        elapsed = int((time.time() - t0) * 1000)
        logger.info("nearest_text found=%s text='%s' elapsed=%dms", found, text, elapsed)
        return NearestTextResponse(found=found, text=text, x=x, y=y)
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))
    except Exception as e:
        logger.error("OCR nearest_text error: %s elapsed=%dms", e, int((time.time() - t0) * 1000), exc_info=True)
        raise HTTPException(status_code=500, detail="OCR inference failed")


@app.post("/ocr/scan_all", response_model=ScanAllResponse)
def scan_all(body: ScanAllRequest) -> ScanAllResponse:
    """Full-image OCR scan, returns all detected text with normalized coordinates. Used for slave pre-cache."""
    t0 = time.time()
    try:
        raw = _ocr.scan_all(body.image)
        elapsed = int((time.time() - t0) * 1000)
        logger.info("scan_all items=%d elapsed=%dms", len(raw), elapsed)
        return ScanAllResponse(items=[OcrItem(text=t, x=x, y=y) for t, x, y in raw])
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))
    except Exception as e:
        logger.error("OCR scan_all error: %s elapsed=%dms", e, int((time.time() - t0) * 1000), exc_info=True)
        raise HTTPException(status_code=500, detail="OCR inference failed")


@app.post("/ocr/find_template", response_model=FindTemplateResponse)
def find_template(body: FindTemplateRequest) -> FindTemplateResponse:
    """SIFT feature matching: locate a template image within a full screenshot."""
    t0 = time.time()
    try:
        found, x, y, score = _ocr.find_template(body.image, body.template)
        elapsed = int((time.time() - t0) * 1000)
        logger.info("find_template found=%s x=%.3f y=%.3f score=%.3f elapsed=%dms",
                    found, x, y, score, elapsed)
        return FindTemplateResponse(found=found, x=x, y=y, score=score)
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))
    except Exception as e:
        logger.error("find_template error: %s elapsed=%dms", e, int((time.time() - t0) * 1000), exc_info=True)
        raise HTTPException(status_code=500, detail="Template matching failed")

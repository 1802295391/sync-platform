import http from './http'
import type { OcrClickResponse, NearestTextResponse, ScanAllResponse } from '../types'

export const ocrClick = (
  image: string,
  text: string,
  hintX: number,
  hintY: number,
): Promise<OcrClickResponse> =>
  http.post<OcrClickResponse>('/ocr/click', { image, text, hintX, hintY }).then(r => r.data)

export const nearestText = (
  image: string,
  hintX: number,
  hintY: number,
): Promise<NearestTextResponse> =>
  http.post<NearestTextResponse>('/ocr/nearest-text', { image, hintX, hintY }).then(r => r.data)

export const scanAll = (image: string): Promise<ScanAllResponse> =>
  http.post<ScanAllResponse>('/ocr/scan-all', { image }).then(r => r.data)

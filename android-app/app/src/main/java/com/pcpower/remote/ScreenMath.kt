package com.pcpower.remote

/** 화면 이미지를 보기 영역 안에 비율을 유지해 맞춘 사각형 (left, top, width, height) */
data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

fun fitRect(boxW: Float, boxH: Float, imgW: Float, imgH: Float): FitRect {
    if (boxW <= 0 || boxH <= 0 || imgW <= 0 || imgH <= 0) return FitRect(0f, 0f, boxW, boxH)
    val scale = minOf(boxW / imgW, boxH / imgH)
    val w = imgW * scale
    val h = imgH * scale
    return FitRect((boxW - w) / 2, (boxH - h) / 2, w, h)
}

/**
 * 손가락 위치(보기 영역 좌표)를 PC 화면의 0~1 좌표로 바꿉니다.
 * 보기는 가운데를 기준으로 [zoom] 배 확대되고 ([panX], [panY]) 만큼 이동해 있습니다.
 * 화면 밖을 누르면 null.
 */
fun toScreenFraction(
    x: Float, y: Float,
    boxW: Float, boxH: Float,
    imgW: Float, imgH: Float,
    zoom: Float, panX: Float, panY: Float,
): Pair<Double, Double>? {
    val cx = boxW / 2
    val cy = boxH / 2
    val contentX = cx + (x - cx - panX) / zoom
    val contentY = cy + (y - cy - panY) / zoom
    val r = fitRect(boxW, boxH, imgW, imgH)
    val fx = (contentX - r.left) / r.width
    val fy = (contentY - r.top) / r.height
    if (fx < -0.02 || fx > 1.02 || fy < -0.02 || fy > 1.02) return null
    return fx.toDouble().coerceIn(0.0, 1.0) to fy.toDouble().coerceIn(0.0, 1.0)
}

/** 확대했을 때 화면이 보기 영역 밖으로 너무 벗어나지 않게 이동 범위를 제한 */
fun clampPan(pan: Float, box: Float, zoom: Float): Float {
    val max = box * (zoom - 1) / 2
    return pan.coerceIn(-max, max)
}

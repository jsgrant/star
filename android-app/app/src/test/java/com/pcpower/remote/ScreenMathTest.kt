package com.pcpower.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenMathTest {
    @Test
    fun fitsWideScreenIntoPortraitBox() {
        // 16:9 화면을 1000x2000 세로 영역에 맞추면 위아래에 여백
        val r = fitRect(1000f, 2000f, 1920f, 1080f)
        assertEquals(0f, r.left, 0.01f)
        assertEquals(1000f, r.width, 0.01f)
        assertEquals(562.5f, r.height, 0.01f)
        assertEquals((2000f - 562.5f) / 2, r.top, 0.01f)
    }

    @Test
    fun centerMapsToCenter() {
        val p = toScreenFraction(500f, 1000f, 1000f, 2000f, 1920f, 1080f, 1f, 0f, 0f)!!
        assertEquals(0.5, p.first, 1e-6)
        assertEquals(0.5, p.second, 1e-6)
    }

    @Test
    fun tapOutsideImageIsIgnored() {
        assertNull(toScreenFraction(500f, 50f, 1000f, 2000f, 1920f, 1080f, 1f, 0f, 0f))
    }

    @Test
    fun zoomAndPanAreUndone() {
        // 2배 확대 후 왼쪽으로 250px 이동: 보기 가운데는 화면의 가로 3/4 지점
        val p = toScreenFraction(500f, 1000f, 1000f, 2000f, 1920f, 1080f, 2f, -500f, 0f)!!
        assertEquals(0.75, p.first, 1e-6)
        assertEquals(0.5, p.second, 1e-6)
    }

    @Test
    fun panIsClamped() {
        assertEquals(500f, clampPan(9999f, 1000f, 2f), 0.01f)
        assertEquals(0f, clampPan(30f, 1000f, 1f), 0.01f)
    }

    @Test
    fun formatsDurations() {
        assertEquals("1시간", formatDuration(3600))
        assertEquals("1시간 30분", formatDuration(5400))
        assertEquals("10초", formatDuration(10))
    }
}

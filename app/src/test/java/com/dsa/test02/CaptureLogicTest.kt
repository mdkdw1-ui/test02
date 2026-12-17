package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureLogicTest {

    private fun gradient(width: Int, height: Int, reverse: Boolean = false, brightness: Int = 0): IntArray {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val ratio = if (width > 1) x.toFloat() / (width - 1) else 0f
                val base = if (reverse) ((1f - ratio) * 255).toInt() else (ratio * 255).toInt()
                val value = (base + brightness).coerceIn(0, 255)
                pixels[y * width + x] = (0xFF shl 24) or (value shl 16) or (value shl 8) or value
            }
        }
        return pixels
    }

    @Test
    fun identicalPixelsGiveDistanceZero() {
        val pixels = gradient(64, 48)
        val hash = FrameFingerprint.hash(pixels, 64, 48)
        assertEquals(0, FrameFingerprint.hammingDistance(hash, hash))
        assertTrue(FrameFingerprint.isSameScreen(hash, hash))
    }

    @Test
    fun mirroredImageIsTreatedAsDifferentScreen() {
        val normal = FrameFingerprint.hash(gradient(64, 48), 64, 48)
        val reversed = FrameFingerprint.hash(gradient(64, 48, reverse = true), 64, 48)
        assertEquals(64, FrameFingerprint.hammingDistance(normal, reversed))
        assertFalse(FrameFingerprint.isSameScreen(normal, reversed))
    }

    @Test
    fun wholeScreenBrightnessChangeKeepsSameFingerprint() {
        val normal = FrameFingerprint.hash(gradient(64, 48), 64, 48)
        val brighter = FrameFingerprint.hash(gradient(64, 48, brightness = 20), 64, 48)
        assertTrue(FrameFingerprint.isSameScreen(normal, brighter))
    }

    @Test(expected = IllegalArgumentException::class)
    fun hashRejectsShortBuffer() {
        FrameFingerprint.hash(IntArray(10), 8, 8)
    }

    @Test
    fun fullHdScreenIsNotScaled() {
        val plan = OcrInputPolicy.target(1080, 2400)
        assertFalse(plan.isScaled)
        assertEquals(1080, plan.width)
        assertEquals(2400, plan.height)
    }

    @Test
    fun veryTallScreenIsScaledToMaxDimensionAndKeepsAspect() {
        val plan = OcrInputPolicy.target(1440, 3200)
        assertTrue(plan.isScaled)
        assertEquals(2560, plan.height)
        assertEquals(1152, plan.width)
        assertEquals(1.25f, plan.scaleX, 0.001f)
    }

    @Test
    fun tooNarrowResultFallsBackToOriginalSize() {
        val plan = OcrInputPolicy.target(3000, 800)
        assertFalse(plan.isScaled)
        assertEquals(3000, plan.width)
        assertEquals(800, plan.height)
    }
}

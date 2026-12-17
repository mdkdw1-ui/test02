package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutLogicTest {

    @Test
    fun fontAlwaysStaysWithinBounds() {
        val cases = listOf(
            Triple(10, 300, 60),
            Triple(40, 300, 60),
            Triple(300, 240, 40),
            Triple(2, 120, 24)
        )
        for ((length, width, height) in cases) {
            val plan = BlockTextLayout.plan(length, width, height, maxFontPx = height * 0.82f)
            assertTrue("font ${plan.fontPx} < min", plan.fontPx >= BlockTextLayout.MIN_FONT_PX - 0.001f)
            assertTrue("font ${plan.fontPx} > max", plan.fontPx <= height * 0.82f + 0.001f)
            assertTrue("box ${plan.boxHeightPx} shorter than source", plan.boxHeightPx >= height)
        }
    }

    @Test
    fun shortTextInLargeBoxUsesMaximumFont() {
        val plan = BlockTextLayout.plan(2, 400, 200, maxFontPx = 30f)
        assertEquals(30f, plan.fontPx, 0.001f)
        assertEquals(1, plan.lines)
        assertTrue(plan.fits)
    }

    @Test
    fun longerTextNeverGetsBiggerFont() {
        val shortPlan = BlockTextLayout.plan(8, 320, 64, maxFontPx = 48f)
        val longPlan = BlockTextLayout.plan(60, 320, 64, maxFontPx = 48f)
        assertTrue(longPlan.fontPx <= shortPlan.fontPx + 0.001f)
        assertTrue(longPlan.lines >= shortPlan.lines)
    }

    @Test
    fun extremelyLongTextIsReportedAsNotFitting() {
        val plan = BlockTextLayout.plan(4000, 80, 24, maxFontPx = 18f)
        assertFalse(plan.fits)
        assertEquals(BlockTextLayout.MIN_FONT_PX, plan.fontPx, 0.001f)
    }

    @Test
    fun emptyTextStillProducesOneLine() {
        val plan = BlockTextLayout.plan(0, 200, 40, maxFontPx = 30f)
        assertEquals(1, plan.lines)
        assertTrue(plan.boxHeightPx >= 40)
    }

    @Test
    fun shortTextIsOneChunk() {
        val chunks = TextChunker.chunk("你好世界")
        assertEquals(listOf("你好世界"), chunks)
    }

    @Test
    fun longTextIsSplitAndRestoresOriginal() {
        val text = buildString {
            repeat(120) { append("这是一个很长的中文句子，需要分段翻译。") }
        }
        val chunks = TextChunker.chunk(text, maxChars = 100)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.none { it.length > 100 })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun splitKeepsNewlinesAndPunctuation() {
        val text = "第一行文字\n第二行文字。第三行很长很长的一句话需要被切开才能发送到服务器！第四行。"
        val chunks = TextChunker.chunk(text, maxChars = 12)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 12 })
    }

    @Test
    fun emptyTextHasNoChunks() {
        assertTrue(TextChunker.chunk("").isEmpty())
    }
}

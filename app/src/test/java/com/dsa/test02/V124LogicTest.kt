package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.24: 화면 위 번역 시안성·유지·다시보기 테스트.
 *
 * - 번역 카드 스타일 토큰([BlockOverlayStyle]): 불투명도·명암비·모서리·여백
 * - 움직임 감지 유예 시간과 연속 임계 디바운스([MotionHideTracker])
 * - 마지막 성공 번역 기억([TranslationRecall])
 * - 플로팅 버블 제스처([BubbleTapTracker])
 * - 버전 값이 build.gradle.kts 와 같은지
 */
class V124LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIsAtLeast124() {
        assertTrue(AppBrand.VERSION_CODE >= 124)
        assertTrue(AppBrand.VERSION_CODE > 123)
        assertEquals(AppBrand.VERSION_NAME, "1." + (AppBrand.VERSION_CODE - 100))
    }

    @Test
    fun versionMatchesBuildGradle() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 버전 검사를 건너뜁니다", dir != null)
        val gradle = File(dir!!, "build.gradle.kts").readText()
        val code = Regex("versionCode\\s*=\\s*(\\d+)").find(gradle)?.groupValues?.get(1)
        val name = Regex("versionName\\s*=\\s*\"([^\"]+)\"").find(gradle)?.groupValues?.get(1)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
        assertEquals(AppBrand.VERSION_CODE, code!!.toInt())
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------- 번역 카드 스타일

    @Test
    fun backgroundIsOpaqueEnoughToHideOriginalText() {
        assertTrue(
            "번역 카드 배경 알파 ${BlockOverlayStyle.alphaOf(BlockOverlayStyle.BACKGROUND)} 는 " +
                "뒤 원문이 비치지 않을 만큼 높아야 합니다",
            BlockOverlayStyle.coversBackdrop()
        )
        assertTrue(BlockOverlayStyle.alphaOf(BlockOverlayStyle.BACKGROUND) >= 0xF0)
    }

    @Test
    fun backgroundIsDarkNavy() {
        val r = BlockOverlayStyle.redOf(BlockOverlayStyle.BACKGROUND)
        val g = BlockOverlayStyle.greenOf(BlockOverlayStyle.BACKGROUND)
        val b = BlockOverlayStyle.blueOf(BlockOverlayStyle.BACKGROUND)
        assertTrue("어두워야 합니다", r < 0x30 && g < 0x30 && b < 0x40)
        assertTrue("푸른 기가 있어야 합니다", b > g && g >= r)
    }

    @Test
    fun textHasHighContrastOnCard() {
        val ratio = BlockOverlayStyle.contrastRatio(
            BlockOverlayStyle.TEXT,
            BlockOverlayStyle.compositeOverBlack(BlockOverlayStyle.BACKGROUND)
        )
        assertTrue("명암비 $ratio 는 7:1 이상이어야 합니다", ratio >= 7.0)
    }

    @Test
    fun textIsOffWhite() {
        val text = BlockOverlayStyle.TEXT
        assertEquals(0xF8, BlockOverlayStyle.redOf(text))
        assertEquals(0xFA, BlockOverlayStyle.greenOf(text))
        assertEquals(0xFC, BlockOverlayStyle.blueOf(text))
    }

    @Test
    fun cardIsRoundedAndThinBordered() {
        assertTrue(BlockOverlayStyle.CORNER_DP in 10..12)
        assertEquals(1, BlockOverlayStyle.BORDER_DP)
        assertEquals(0x80, BlockOverlayStyle.alphaOf(BlockOverlayStyle.BORDER))
        val r = BlockOverlayStyle.redOf(BlockOverlayStyle.BORDER)
        val g = BlockOverlayStyle.greenOf(BlockOverlayStyle.BORDER)
        val b = BlockOverlayStyle.blueOf(BlockOverlayStyle.BORDER)
        assertTrue("스카이블루 계열이어야 합니다", b > g && g > r)
    }

    @Test
    fun shadowAndSpacingAreSet() {
        assertTrue(BlockOverlayStyle.alphaOf(BlockOverlayStyle.SHADOW) in 1..0x80)
        assertTrue(BlockOverlayStyle.SHADOW_LAYERS >= 2)
        assertTrue(BlockOverlayStyle.SHADOW_OFFSET_DP > 0f)
        assertTrue(BlockOverlayStyle.SHADOW_SPREAD_DP > 0f)
        assertTrue(BlockOverlayStyle.MIN_PAD_X_DP >= 4f)
        assertTrue(BlockOverlayStyle.MIN_PAD_Y_DP >= 2f)
        assertTrue(BlockOverlayStyle.LINE_SPACING_EXTRA_DP > 0f)
        assertTrue(BlockOverlayStyle.MIN_FONT_DP >= 10f)
        assertTrue(BlockOverlayStyle.LINE_SPACING_MULT >= 1.1f)
    }

    // --------------------------------------------- 움직임 유예·디바운스

    @Test
    fun motionIsIgnoredDuringGracePeriod() {
        val tracker = MotionHideTracker()
        tracker.restart(0L)
        val early = tracker.evaluate(MotionHidePolicy.GRACE_MS - 1, 0.95f, pinned = false)
        assertTrue(early.ignoredByGrace)
        assertFalse(early.shouldHide)
        val second = tracker.evaluate(MotionHidePolicy.GRACE_MS - 220, 0.95f, pinned = false)
        assertFalse("유예 시간 안에서는 아무리 많이 바뀌어도 숨기지 않습니다", second.shouldHide)
    }

    @Test
    fun motionAfterGraceNeedsConsecutiveHits() {
        val tracker = MotionHideTracker()
        tracker.restart(0L)
        val first = tracker.evaluate(MotionHidePolicy.GRACE_MS + 1, 0.5f, pinned = false)
        assertFalse("첫 표본만으로는 숨기지 않습니다", first.shouldHide)
        assertEquals(1, first.streak)
        val second = tracker.evaluate(MotionHidePolicy.GRACE_MS + 221, 0.5f, pinned = false)
        assertTrue("연속 두 번째 표본에서 숨깁니다", second.shouldHide)
    }

    @Test
    fun singleSpikeDoesNotHide() {
        val tracker = MotionHideTracker()
        tracker.restart(0L)
        tracker.evaluate(3_000, 0.9f, pinned = false)
        val quiet = tracker.evaluate(3_220, 0.0f, pinned = false)
        assertEquals(0, quiet.streak)
        assertFalse(quiet.shouldHide)
        val again = tracker.evaluate(3_440, 0.9f, pinned = false)
        assertFalse("한 번씩 띄는 변화는 무시합니다", again.shouldHide)
    }

    @Test
    fun smallJitterBelowThresholdNeverHides() {
        val tracker = MotionHideTracker()
        tracker.restart(0L)
        var now = MotionHidePolicy.GRACE_MS + 1
        repeat(10) {
            val decision = tracker.evaluate(now, 0.12f, pinned = false)
            assertFalse(decision.shouldHide)
            now += MotionHidePolicy.POLL_MS
        }
    }

    @Test
    fun pinnedOverlayNeverHides() {
        val tracker = MotionHideTracker()
        tracker.restart(0L)
        var now = MotionHidePolicy.GRACE_MS + 1
        repeat(10) {
            val decision = tracker.evaluate(now, 0.99f, pinned = true)
            assertFalse("고정 중에는 화면이 움직여도 유지합니다", decision.shouldHide)
            now += MotionHidePolicy.POLL_MS
        }
    }

    @Test
    fun unpinRestartsGrace() {
        val tracker = MotionHideTracker()
        tracker.restart(0L)
        tracker.evaluate(10_000, 0.99f, pinned = true)
        // 고정을 풀면 다시 유예 시간부터 셉니다.
        tracker.restart(10_000)
        val justAfter = tracker.evaluate(10_100, 0.99f, pinned = false)
        assertFalse(justAfter.shouldHide)
        assertTrue(justAfter.ignoredByGrace)
    }

    @Test
    fun policyValuesAreConservative() {
        assertTrue(MotionHidePolicy.GRACE_MS >= 2_000L)
        assertTrue(MotionHidePolicy.HIDE_THRESHOLD >= 0.12f)
        assertTrue(MotionHidePolicy.REQUIRED_HITS >= 2)
        assertTrue(MotionHidePolicy.isMeaningfulChange(0.2f))
        assertFalse(MotionHidePolicy.isMeaningfulChange(0.05f))
    }

    // ------------------------------------------------- 방금 번역 다시 보기

    @Test
    fun recallStartsEmpty() {
        val recall = TranslationRecall()
        assertFalse(recall.isAvailable)
        assertNull(recall.peek())
        assertEquals(TranslationRecall.Kind.NONE, recall.kind)
        assertEquals(TranslationRecall.BASE_LABEL, recall.label())
    }

    @Test
    fun recallKeepsLastSuccessfulBlocks() {
        val recall = TranslationRecall()
        val blocks = listOf("가", "나", "다")
        recall.recordBlocks(blocks, blocks.size, 1_000L)
        assertTrue(recall.isAvailable)
        val entry = recall.peek()
        assertNotNull(entry)
        assertTrue(entry!!.isBlocks)
        assertEquals(3, entry.lineCount)
        assertEquals(1_000L, entry.recordedAtMs)
        assertEquals(blocks, entry.payload)
        assertTrue(recall.label().contains("3줄"))
    }

    @Test
    fun recallIgnoresEmptyBlocks() {
        val recall = TranslationRecall()
        recall.recordBlocks(listOf("가"), 1, 1_000L)
        recall.recordBlocks(emptyList<String>(), 0, 2_000L)
        assertEquals("빈 결과로 기존 기억을 덮어쓰지 않습니다", 1_000L, recall.peek()!!.recordedAtMs)
        assertEquals(1, recall.peek()!!.lineCount)
    }

    @Test
    fun recallRemembersText() {
        val recall = TranslationRecall()
        recall.recordText("안녕하세요", 500L)
        assertTrue(recall.isAvailable)
        assertTrue(recall.peek()!!.isText)
        assertEquals("안녕하세요", recall.peek()!!.payload)
        assertEquals(TranslationRecall.BASE_LABEL, recall.label())
    }

    @Test
    fun recallIgnoresBlankText() {
        val recall = TranslationRecall()
        recall.recordText("  ", 100L)
        assertFalse(recall.isAvailable)
    }

    @Test
    fun recallLastWriteWins() {
        val recall = TranslationRecall()
        recall.recordBlocks(listOf("가"), 1, 100L)
        recall.recordText("텍스트", 200L)
        assertEquals(TranslationRecall.Kind.TEXT, recall.kind)
        recall.recordBlocks(listOf("가", "나"), 2, 300L)
        assertEquals(TranslationRecall.Kind.BLOCKS, recall.kind)
        assertEquals(2, recall.peek()!!.lineCount)
    }

    @Test
    fun recallClearRemovesMemory() {
        val recall = TranslationRecall()
        recall.recordBlocks(listOf("가"), 1, 100L)
        recall.clear()
        assertFalse(recall.isAvailable)
    }

    // ------------------------------------------------------ 버블 제스처

    @Test
    fun twoQuickTapsAreDoubleTap() {
        val taps = BubbleTapTracker()
        assertFalse(taps.onTap(1_000L))
        assertTrue("300ms 안의 두 번째 탭은 두 번 탭입니다", taps.onTap(1_200L))
        assertFalse(taps.hasPendingTap)
    }

    @Test
    fun singleTapIsConfirmedAfterWindow() {
        val taps = BubbleTapTracker()
        taps.onTap(1_000L)
        assertFalse("아직 두 번 탭일 수 있습니다", taps.confirmSingleTap(1_150L))
        assertTrue(taps.confirmSingleTap(1_300L))
        assertFalse("확정된 탭은 다시 확정되지 않습니다", taps.confirmSingleTap(1_500L))
    }

    @Test
    fun slowSecondTapStartsNewTap() {
        val taps = BubbleTapTracker()
        taps.onTap(1_000L)
        assertTrue(taps.confirmSingleTap(1_400L))
        assertFalse("창을 지난 뒤의 탭은 새 단독 탭입니다", taps.onTap(1_600L))
    }

    @Test
    fun cancelDropsPendingTap() {
        val taps = BubbleTapTracker()
        taps.onTap(1_000L)
        taps.cancel()
        assertFalse(taps.confirmSingleTap(2_000L))
        assertFalse(taps.hasPendingTap)
    }

    @Test
    fun gestureTimingsAreReasonable() {
        assertTrue(BubbleGestureSpec.LONG_PRESS_MS in 400L..700L)
        assertTrue(BubbleGestureSpec.DOUBLE_TAP_MS in 200L..400L)
        assertTrue(BubbleGestureSpec.TAP_SLOP_DP >= 8f)
    }

    // -------------------------------------------------------------

    private fun moduleDir(): File? {
        var current: File? = File(".").absoluteFile
        var guard = 0
        while (current != null && guard < 8) {
            val strings = File(current, "src/main/res/values/strings.xml")
            if (strings.exists()) return current
            val nested = File(current, "app/src/main/res/values/strings.xml")
            if (nested.exists()) return File(current, "app")
            current = current.parentFile
            guard++
        }
        return null
    }
}

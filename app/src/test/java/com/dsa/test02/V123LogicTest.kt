package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * v1.23: 앱 이름·아이콘 자산·플로팅 배치 규칙 테스트.
 *
 * - `strings.xml` 의 app_name 과 [AppBrand.NAME] 이 같은지
 * - `app/build.gradle.kts` 의 versionCode/versionName 과 [AppBrand] 상수가 같은지
 * - 밀도별 런처 아이콘 PNG 크기, 둥근 아이콘 모서리 투명도
 * - Adaptive Icon 전경 PNG 가 66/108 세이프존 안에 들어오는지
 * - 플로팅 버블의 가장자리 스냅·화면 자르기·메뉴 위치 규칙
 */
class V123LogicTest {

    // ------------------------------------------------------------ 앱 이름/버전

    @Test
    fun appNameMatchesStringsResource() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 자원 검사를 건너뜁니다", dir != null)
        val strings = File(dir!!, "src/main/res/values/strings.xml").readText()
        val match = Regex("<string name=\"app_name\">([^<]*)</string>").find(strings)
        assertNotNull("strings.xml 에 app_name 이 없습니다", match)
        assertEquals("My 화면번역", AppBrand.NAME)
        assertEquals(AppBrand.NAME, match!!.groupValues[1])
        // 알림·메뉴 헤더도 같은 이름을 씁니다.
        assertEquals(AppBrand.NAME, AppBrand.NOTIFICATION_TITLE)
        assertEquals(AppBrand.NAME, AppBrand.HEADER_TITLE)
        assertTrue(AppBrand.titleWithVersion().startsWith(AppBrand.NAME))
        assertTrue(AppBrand.titleWithVersion().contains(AppBrand.VERSION_NAME))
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

    @Test
    fun versionIsNewerThan123() {
        assertTrue(AppBrand.VERSION_CODE > 123)
        assertTrue(AppBrand.VERSION_NAME.startsWith("1."))
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
    }

    // ------------------------------------------------------------ 아이콘 자산

    @Test
    fun launcherIconFilesExistPerDensityWithExpectedSize() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 아이콘 검사를 건너뜁니다", dir != null)
        for (density in LauncherIconSpec.densities) {
            val expected = LauncherIconSpec.launcherPx.getValue(density)
            for (name in listOf("ic_launcher.png", "ic_launcher_round.png")) {
                val file = File(dir!!, "src/main/res/mipmap-$density/$name")
                assertTrue("$density/$name 이 없습니다", file.exists())
                val image = readPng(file)
                assertEquals("$density/$name 크기", expected.toLong(), image.width.toLong())
                assertEquals("$density/$name 크기", expected.toLong(), image.height.toLong())
            }
        }
    }

    @Test
    fun adaptiveForegroundExistsPerDensity() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 아이콘 검사를 건너뜁니다", dir != null)
        for (density in LauncherIconSpec.densities) {
            val expected = LauncherIconSpec.adaptiveCanvasPx.getValue(density)
            val file = File(dir!!, "src/main/res/mipmap-$density/ic_launcher_foreground.png")
            assertTrue("$density/ic_launcher_foreground.png 이 없습니다", file.exists())
            val image = readPng(file)
            assertEquals(expected.toLong(), image.width.toLong())
            assertEquals(expected.toLong(), image.height.toLong())
        }
        // 세이프존: 108dp 캔버스의 66dp
        assertEquals(66f / 108f, LauncherIconSpec.SAFE_ZONE_RATIO, 0.0001f)
        assertEquals(66f, LauncherIconSpec.safeCircleDiameter(108), 0.001f)
    }

    @Test
    fun adaptiveForegroundStaysInsideSafeZone() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 아이콘 검사를 건너뜁니다", dir != null)
        for (density in LauncherIconSpec.densities) {
            val file = File(dir!!, "src/main/res/mipmap-$density/ic_launcher_foreground.png")
            val image = readPng(file)
            val cx = image.width / 2.0
            val cy = image.height / 2.0
            val safeRadius = LauncherIconSpec.safeCircleDiameter(image.width) / 2.0
            var farthest = 0.0
            var opaque = 0
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    val alpha = image.alphaAt(x, y)
                    if (alpha <= 8) continue
                    opaque++
                    val dx = (x + 0.5) - cx
                    val dy = (y + 0.5) - cy
                    val distance = sqrt(dx * dx + dy * dy)
                    if (distance > farthest) farthest = distance
                }
            }
            assertTrue("$density 전경이 비어 있습니다", opaque > 0)
            assertTrue(
                "$density 전경이 세이프존(${safeRadius})을 넘습니다: ${farthest}",
                farthest <= safeRadius
            )
            // 그림자까지 포함해도 캔버스 가장자리에는 닿지 않아야 합니다.
            assertTrue(farthest < image.width / 2.0 - 2.0)
        }
    }

    @Test
    fun legacyLauncherIconHasTransparentRoundedCorners() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 아이콘 검사를 건너뜁니다", dir != null)
        val file = File(dir!!, "src/main/res/mipmap-xxxhdpi/ic_launcher.png")
        val image = readPng(file)
        assertEquals(0L, image.alphaAt(0, 0).toLong())
        assertEquals(0L, image.alphaAt(image.width - 1, 0).toLong())
        assertEquals(255L, image.alphaAt(image.width / 2, image.height / 2).toLong())
    }

    @Test
    fun roundIconCornersAreTransparentAndCenterIsOpaque() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 아이콘 검사를 건너뜁니다", dir != null)
        val file = File(dir!!, "src/main/res/mipmap-xxxhdpi/ic_launcher_round.png")
        val image = readPng(file)
        assertEquals(0L, image.alphaAt(0, 0).toLong())
        assertEquals(255L, image.alphaAt(image.width / 2, image.height / 2).toLong())
        // 원형이므로 모서리뿐 아니라 원 밖(모서리 안쪽)도 투명합니다.
        assertEquals(0L, image.alphaAt(image.width / 20, image.height / 20).toLong())
    }

    @Test
    fun previewImageIsLargeEnough() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 아이콘 검사를 건너뜁니다", dir != null)
        val candidates = listOf(
            File(dir!!.parentFile, "downloads/test02-v123-icon.png"),
            File("/workspace/downloads/test02-v123-icon.png")
        )
        val preview = candidates.firstOrNull { it.exists() }
        // 미리보기는 저장소 밖(작업 공간 downloads)에 두므로, 없으면 최소 크기 규칙만 확인합니다.
        assertEquals(512, LauncherIconSpec.PREVIEW_MIN_PX)
        if (preview != null) {
            val image = readPng(preview)
            assertTrue("미리보기는 512px 이상이어야 합니다", image.width >= LauncherIconSpec.PREVIEW_MIN_PX)
            assertEquals(image.width.toLong(), image.height.toLong())
        }
    }

    // ------------------------------------------------- 플로팅 버블 배치 규칙

    private val screenW = 1080
    private val screenH = 2400
    private val bubble = 152
    private val margin = 26
    private val snap = 42

    @Test
    fun settleSnapsBubbleToNearestEdge() {
        // 왼쪽 가장자리 근처 → 왼쪽에 붙음
        assertEquals(
            FloatingUiSpec.Position(margin, 600),
            FloatingUiSpec.settle(margin + 20, 600, bubble, bubble, screenW, screenH, margin, snap)
        )
        // 오른쪽 가장자리 근처 → 오른쪽에 붙음
        val rightMax = screenW - bubble - margin
        assertEquals(
            FloatingUiSpec.Position(rightMax, 600),
            FloatingUiSpec.settle(rightMax - 20, 600, bubble, bubble, screenW, screenH, margin, snap)
        )
        // 위·아래도 같은 규칙
        assertEquals(
            FloatingUiSpec.Position(400, margin),
            FloatingUiSpec.settle(400, margin + 10, bubble, bubble, screenW, screenH, margin, snap)
        )
        assertEquals(
            FloatingUiSpec.Position(400, screenH - bubble - margin),
            FloatingUiSpec.settle(400, screenH - bubble - margin - 10, bubble, bubble, screenW, screenH, margin, snap)
        )
    }

    @Test
    fun settleKeepsFreePositionInTheMiddle() {
        val middle = FloatingUiSpec.settle(400, 800, bubble, bubble, screenW, screenH, margin, snap)
        assertEquals(400, middle.x)
        assertEquals(800, middle.y)
    }

    @Test
    fun settleNeverLeavesTheScreen() {
        val left = FloatingUiSpec.settle(-500, -500, bubble, bubble, screenW, screenH, margin, snap)
        assertEquals(margin, left.x)
        assertEquals(margin, left.y)
        val right = FloatingUiSpec.settle(5000, 5000, bubble, bubble, screenW, screenH, margin, snap)
        assertEquals(screenW - bubble - margin, right.x)
        assertEquals(screenH - bubble - margin, right.y)
    }

    @Test
    fun clampKeepsBubbleInsideWhileDragging() {
        val clamped = FloatingUiSpec.clamp(-40, 3000, bubble, bubble, screenW, screenH, margin)
        assertEquals(margin, clamped.x)
        assertEquals(screenH - bubble - margin, clamped.y)
    }

    @Test
    fun menuOpensOnTheSideWithRoom() {
        // 버블이 왼쪽에 있으면 메뉴는 오른쪽
        val rightSide = FloatingUiSpec.menuPosition(
            bubble = FloatingUiSpec.Position(margin, 700),
            bubbleSize = bubble,
            menuWidth = 520,
            menuHeight = 700,
            screenWidth = screenW,
            screenHeight = screenH,
            gapPx = 26,
            marginPx = margin
        )
        assertEquals(margin + bubble + 26, rightSide.x)
        assertEquals(700, rightSide.y)

        // 버블이 오른쪽에 있으면 메뉴는 왼쪽
        val bubbleX = screenW - bubble - margin
        val leftSide = FloatingUiSpec.menuPosition(
            bubble = FloatingUiSpec.Position(bubbleX, 700),
            bubbleSize = bubble,
            menuWidth = 520,
            menuHeight = 700,
            screenWidth = screenW,
            screenHeight = screenH,
            gapPx = 26,
            marginPx = margin
        )
        assertEquals(bubbleX - 520 - 26, leftSide.x)
    }

    @Test
    fun menuStaysInsideScreenAtBottom() {
        val position = FloatingUiSpec.menuPosition(
            bubble = FloatingUiSpec.Position(400, screenH - bubble - margin),
            bubbleSize = bubble,
            menuWidth = 520,
            menuHeight = 760,
            screenWidth = screenW,
            screenHeight = screenH,
            gapPx = 26,
            marginPx = margin
        )
        assertTrue(position.y + 760 <= screenH)
        assertTrue(position.y >= margin)
    }

    // ---------------------------------------------------- 상태·스타일 상수

    @Test
    fun bubbleStatesUseDistinctColorsAndKoreanLabels() {
        val colors = FloatingUiSpec.BubbleState.values().map { FloatingUiSpec.badgeColor(it) }
        assertEquals(colors.size, colors.distinct().size)
        assertTrue(FloatingUiSpec.statusLabel(FloatingUiSpec.BubbleState.WORKING).contains("번역"))
        assertTrue(FloatingUiSpec.statusLabel(FloatingUiSpec.BubbleState.READY).isNotBlank())
        assertTrue(FloatingUiSpec.statusLabel(FloatingUiSpec.BubbleState.IDLE).isNotBlank())
    }

    @Test
    fun designTokensAreSane() {
        // 버블은 손가락으로 누르기 좋은 크기(48~72dp)이고, 메뉴 줄은 44dp 이상입니다.
        assertTrue(FloatingUiSpec.BUBBLE_SIZE_DP in 48..72)
        assertTrue(FloatingUiSpec.MENU_ROW_HEIGHT_DP >= 44)
        assertTrue(FloatingUiSpec.MENU_WIDTH_DP >= 160)
        assertTrue(FloatingUiSpec.BUBBLE_EDGE_SNAP_DP > 0)
        assertTrue(FloatingUiSpec.BUBBLE_DRAG_SLOP_DP < FloatingUiSpec.BUBBLE_SIZE_DP)
        // 번역 상자는 둥글되 모서리가 과하지 않게(4~16dp).
        assertTrue(FloatingUiSpec.OVERLAY_CORNER_DP in 4..16)
        // 다크 글래스 배경은 반투명이어야 아래 화면이 비칩니다.
        val alpha = FloatingUiSpec.COL_OVERLAY_BG ushr 24
        assertTrue(alpha in 0x80..0xF0)
        assertFalse(FloatingUiSpec.COL_CARD_STROKE == 0)
        // 종료 버튼 포인트(코랄)는 텍스트 색과 구분됩니다.
        assertFalse(FloatingUiSpec.COL_CORAL == FloatingUiSpec.COL_TEXT)
    }


    // --------------------------------------------------------- PNG 디코더

    /** 테스트용 최소 PNG 디코더(8bit RGBA, 비인터레이스). */
    private class RgbaImage(val width: Int, val height: Int, private val pixels: IntArray) {
        fun alphaAt(x: Int, y: Int): Int = pixels[y * width + x] ushr 24
        fun colorAt(x: Int, y: Int): Int = pixels[y * width + x]
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = abs(p - a)
        val pb = abs(p - b)
        val pc = abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }

    private fun readPng(file: File): RgbaImage {
        val bytes = file.readBytes()
        val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        for (i in signature.indices) assertEquals("PNG 시그니처", signature[i], bytes[i])
        var pos = 8
        var width = 0
        var height = 0
        val idat = ByteArrayOutputStream()
        while (pos + 8 <= bytes.size) {
            val length = readInt(bytes, pos)
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            val dataStart = pos + 8
            when (type) {
                "IHDR" -> {
                    width = readInt(bytes, dataStart)
                    height = readInt(bytes, dataStart + 4)
                    val bitDepth = bytes[dataStart + 8].toInt()
                    val colorType = bytes[dataStart + 9].toInt()
                    val interlace = bytes[dataStart + 12].toInt()
                    assertEquals("8bit", 8L, bitDepth.toLong())
                    assertEquals("RGBA", 6L, colorType.toLong())
                    assertEquals("비인터레이스", 0L, interlace.toLong())
                }
                "IDAT" -> idat.write(bytes, dataStart, length)
            }
            pos = dataStart + length + 4
        }
        assertTrue("PNG 크기를 읽지 못했습니다", width > 0 && height > 0)
        val inflater = java.util.zip.Inflater()
        inflater.setInput(idat.toByteArray())
        val rawOut = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (!inflater.finished()) {
            val read = inflater.inflate(buffer)
            if (read == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                rawOut.write(buffer, 0, read)
            }
        }
        inflater.end()
        val raw = rawOut.toByteArray()
        val bpp = 4
        val stride = width * bpp
        val pixels = IntArray(width * height)
        val previous = ByteArray(stride)
        val current = ByteArray(stride)
        var offset = 0
        for (y in 0 until height) {
            val filter = raw[offset++].toInt() and 0xFF
            System.arraycopy(raw, offset, current, 0, stride)
            offset += stride
            for (i in 0 until stride) {
                val a = if (i >= bpp) current[i - bpp].toInt() and 0xFF else 0
                val b = previous[i].toInt() and 0xFF
                val c = if (i >= bpp) previous[i - bpp].toInt() and 0xFF else 0
                val x = current[i].toInt() and 0xFF
                val value = when (filter) {
                    0 -> x
                    1 -> x + a
                    2 -> x + b
                    3 -> x + (a + b) / 2
                    4 -> x + paeth(a, b, c)
                    else -> throw IllegalStateException("지원하지 않는 PNG 필터: $filter")
                }
                current[i] = (value and 0xFF).toByte()
            }
            for (x in 0 until width) {
                val i = x * bpp
                val r = current[i].toInt() and 0xFF
                val g = current[i + 1].toInt() and 0xFF
                val b = current[i + 2].toInt() and 0xFF
                val a = current[i + 3].toInt() and 0xFF
                pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            System.arraycopy(current, 0, previous, 0, stride)
        }
        return RgbaImage(width, height, pixels)
    }

    /** 테스트를 실행하는 app 모듈 디렉터리를 찾습니다(없으면 null). */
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

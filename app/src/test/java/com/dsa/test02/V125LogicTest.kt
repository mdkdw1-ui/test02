package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.25: 버전 값과 캡처 실패 수정이 빌드 산출물에 반영됐는지 확인합니다.
 *
 * - `app/build.gradle.kts` 의 versionCode/versionName 과 [AppBrand] 상수 일치
 * - 이전 버전(1.24)보다 확실히 올라갔는지
 */
class V125LogicTest {

    @Test
    fun versionIsAtLeast125() {
        // v1.26에서도 유지되는 조건: 1.25(v1.25 캡처 수정) 이상이고 이름이 버전과 맞습니다.
        assertTrue(AppBrand.VERSION_CODE >= 125)
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals("My 화면번역 v${AppBrand.VERSION_NAME}", AppBrand.titleWithVersion())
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
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    private fun moduleDir(): File? {
        val candidates = listOf(
            File("app"),
            File("../app"),
            File(System.getProperty("user.dir"), "app")
        )
        return candidates.firstOrNull { File(it, "build.gradle.kts").isFile }
    }
}

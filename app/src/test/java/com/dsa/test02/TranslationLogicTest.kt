package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationLogicTest {

    @Test
    fun cacheReturnsStoredValue() {
        val cache = TranslateCache(4)
        cache.put("你好", "안녕")
        assertEquals("안녕", cache.get("你好"))
    }

    @Test
    fun cacheEvictsLeastRecentlyUsedEntry() {
        val cache = TranslateCache(2)
        cache.put("a", "A")
        cache.put("b", "B")
        assertEquals("A", cache.get("a"))
        cache.put("c", "C")
        assertEquals(2, cache.size())
        assertNull(cache.get("b"))
        assertEquals("A", cache.get("a"))
        assertEquals("C", cache.get("c"))
    }

    @Test
    fun blankEndpointUsesDefaultServer() {
        val url = EndpointPolicy.buildUrl("", "你好")
        assertTrue(url.startsWith(EndpointPolicy.DEFAULT_ENDPOINT))
        assertTrue(url.contains("?q="))
        assertTrue(url.contains("&langpair=zh|ko"))
    }

    @Test
    fun endpointWithQueryGetsAmpersand() {
        val url = EndpointPolicy.buildUrl("https://example.com/translate?key=abc", "你好")
        assertTrue(url.startsWith("https://example.com/translate?key=abc&q="))
        assertFalse(url.contains("?key=abc?q="))
    }

    @Test
    fun textIsUrlEncoded() {
        val url = EndpointPolicy.buildUrl("https://example.com/t", "你好 世界")
        assertFalse(url.contains(" "))
        assertTrue(url.contains("%E4%BD%A0"))
    }

    @Test
    fun customLanguagePairIsPreserved() {
        val url = EndpointPolicy.buildUrl("https://example.com/t", "hello", "en|ko")
        assertTrue(url.endsWith("&langpair=en|ko"))
    }
}

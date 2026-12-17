package com.dsa.test02

import java.net.URLEncoder

/**
 * 번역 서버 주소를 요청 URL로 만듭니다.
 *
 * 앱 설정에 넣는 주소는 MyMemory 형식(`...?q=원문&langpair=zh|ko`)을 그대로 받는
 * 아무 서버나 됩니다. 주소에 이미 `?`가 있으면 `&`로 이어 붙여, 쿼리가 두 번
 * 붙어 서버가 첫 값만 읽는 일을 막습니다.
 */
object EndpointPolicy {
    const val DEFAULT_ENDPOINT = "https://api.mymemory.translated.net/get"
    const val DEFAULT_PAIR = "zh|ko"

    fun buildUrl(endpoint: String, text: String, pair: String = DEFAULT_PAIR): String {
        val base = endpoint.ifBlank { DEFAULT_ENDPOINT }
        val separator = if (base.contains('?')) '&' else '?'
        val encoded = URLEncoder.encode(text, "UTF-8")
        return "$base$separator" + "q=" + encoded + "&langpair=" + pair
    }
}

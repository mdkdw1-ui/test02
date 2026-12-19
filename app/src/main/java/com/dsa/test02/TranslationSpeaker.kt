package com.dsa.test02

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * v1.36: 번역문 TTS 읽어주기 헬퍼.
 *
 * - 첫 읽기 요청 때 TextToSpeech 를 만듭니다(서비스 시작 비용을 늘이지 않음).
 * - 엔진 초기화가 끝나기 전에 들어온 요청은 [pendingText] 에 담아 두었다가 초기화되면 바로 읽습니다.
 * - 초기화 실패·읽기 실패는 [onUnavailable] 로 알려 화면에 안내를 띄우게 합니다(예외로 죽지 않음).
 * - [shutdown] 은 서비스 종료·파괴 때 반드시 부릅니다(TTS 엔진 바인딩 해제).
 */
class TranslationSpeaker(
    context: Context,
    private val onUnavailable: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private var released = false
    private var pendingText: String? = null
    private var pendingTag: String = "ko-KR"
    private var utteranceSeq = 0L

    val isReady: Boolean get() = ready

    /** [text] 를 [langCode] 발음으로 읽습니다. 빈 문자열은 무시합니다. */
    fun speak(text: String, langCode: String) {
        val prepared = SpeechTextPolicy.prepare(text)
        if (prepared.isEmpty()) return
        released = false
        val tag = SpeechTextPolicy.localeTag(langCode)
        if (failed) {
            // 이전 초기화가 실패했으면 한 번 더 시도합니다(설치 직후 등 일시적 실패 대비).
            failed = false
            destroyEngine()
        }
        if (tts == null) {
            pendingText = prepared
            pendingTag = tag
            ensure()
            return
        }
        if (!ready) {
            pendingText = prepared
            pendingTag = tag
            return
        }
        speakNow(prepared, tag)
    }

    private fun ensure() {
        if (tts != null || released) return
        val created = runCatching {
            TextToSpeech(appContext) { status -> onInit(status) }
        }.getOrNull()
        if (created == null) {
            failed = true
            pendingText = null
            onUnavailable()
            return
        }
        tts = created
    }

    private fun onInit(status: Int) {
        if (released) {
            ready = false
            destroyEngine()
            return
        }
        if (status != TextToSpeech.SUCCESS) {
            failed = true
            ready = false
            destroyEngine()
            pendingText = null
            onUnavailable()
            return
        }
        ready = true
        val text = pendingText
        val tag = pendingTag
        pendingText = null
        if (text != null) speakNow(text, tag)
    }

    private fun speakNow(text: String, tag: String) {
        val engine = tts ?: return
        val requested = runCatching { Locale.forLanguageTag(tag) }.getOrDefault(Locale.KOREAN)
        val result = runCatching { engine.setLanguage(requested) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            // 대상 언어 음성 데이터가 없으면 한국어 음성으로 대신 읽습니다.
            runCatching { engine.setLanguage(Locale.KOREAN) }
        }
        runCatching { engine.setSpeechRate(1.0f) }
        runCatching { engine.setPitch(1.0f) }
        val utteranceId = "translation-${++utteranceSeq}"
        val queued = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (queued == TextToSpeech.ERROR) onUnavailable()
    }

    /** 읽기를 즉시 멈춥니다. */
    fun stop() {
        pendingText = null
        runCatching { tts?.stop() }
    }

    /** 엔진을 정리합니다(서비스 onDestroy·완전 종료). */
    fun shutdown() {
        released = true
        pendingText = null
        ready = false
        destroyEngine()
    }

    private fun destroyEngine() {
        val engine = tts
        tts = null
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
    }
}

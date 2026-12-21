package com.dsa.test02

import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.nl.translate.Translator as MlKitTranslator
import java.util.concurrent.TimeUnit

/**
 * ML Kit 온디바이스 번역(com.google.mlkit:translate).
 *
 * 참고(overlay-translator: MlKitOnDeviceTranslator / MlKitSourceModelPolicy /
 * MlKitModelDownloadPolicy):
 * - ML Kit Translate는 원문 언어를 명시해야 하므로, '자동'은 OCR 글자 종류로
 *   고른 언어를 넘겨받습니다. v1.41부터 '자동' 해석은 [AutoLanguageGuard]를 거쳐
 *   짧은 라틴 UI 라벨이 희귀 언어로 오판되는 것을 막습니다.
 * - 언어 모델은 언어별로 한 번만 받으면 인터넷·방화벽 없이 로컬에서 번역합니다.
 * - 최초 모델 다운로드는 Google 서버를 쓰므로 중국 망에서는 막힐 수 있습니다.
 *   그래서 다운로드 실패를 정상적인 실패로 돌려주고, 호출 쪽(자동 엔진)이
 *   온라인 번역으로 폴백합니다.
 * - 클라이언트는 언어쌍마다 하나씩 만들어 재사용합니다.
 */
object MlKitLocalTranslator {
    private const val DOWNLOAD_TIMEOUT_MS = 20_000L
    private const val TRANSLATE_TIMEOUT_MS = 8_000L
    private const val READY_TTL_MS = 10_000L
    private const val CHECK_TIMEOUT_MS = 2_000L

    private data class ReadyStamp(val at: Long, val ready: Boolean)

    private val lock = Any()
    private val clients = HashMap<String, MlKitTranslator>()
    private val readyCache = HashMap<String, ReadyStamp>()
    private val backgroundRequested = HashSet<String>()

    /**
     * 한 문자열을 로컬 번역합니다. 실패하면 null.
     * [allowDownload]가 false이면 이미 받아 둔 모델이 있을 때만 번역합니다(자동 엔진의 빠른 경로).
     */
    fun translate(
        text: String,
        sourceCode: String,
        targetCode: String,
        allowDownload: Boolean
    ): String? {
        // v1.41: 'auto'는 ML Kit가 지원하지 않으며(태그 빈 문자열), 카탈로그 밖 희귀 언어도 거부합니다.
        if (LanguageCatalog.normalizeSource(sourceCode) == LanguageCatalog.AUTO) return null
        val source = LanguageCatalog.mlKitTag(sourceCode)
        val target = LanguageCatalog.mlKitTag(targetCode)
        if (source.isEmpty() || target.isEmpty()) return null
        if (source == target) return text
        val ready = isReadyTag(source, target)
        if (!ready && !allowDownload) return null
        val client = clientFor(source, target) ?: return null
        return try {
            if (!ready) {
                val conditions = DownloadConditions.Builder().build()
                Tasks.await(
                    client.downloadModelIfNeeded(conditions),
                    DOWNLOAD_TIMEOUT_MS,
                    TimeUnit.MILLISECONDS
                )
                invalidate(source, target)
            }
            val result = Tasks.await(client.translate(text), TRANSLATE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            result?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    /** 이 언어쌍을 지금 로컬로 번역할 수 있는지(모델이 기기에 있는지) 확인합니다. */
    fun isReady(sourceCode: String, targetCode: String): Boolean {
        if (LanguageCatalog.normalizeSource(sourceCode) == LanguageCatalog.AUTO) return false
        val source = LanguageCatalog.mlKitTag(sourceCode)
        val target = LanguageCatalog.mlKitTag(targetCode)
        if (source.isEmpty() || target.isEmpty()) return false
        if (source == target) return true
        return isReadyTag(source, target)
    }

    /**
     * 자동 엔진이 온라인으로 폴백할 때, 다음 번에는 로컬로 번역할 수 있도록
     * 모델 다운로드를 백그라운드에서 한 번만 시도합니다.
     */
    fun requestBackgroundDownload(sourceCode: String, targetCode: String) {
        val source = LanguageCatalog.mlKitTag(sourceCode)
        val target = LanguageCatalog.mlKitTag(targetCode)
        if (source.isEmpty() || target.isEmpty() || source == target) return
        val key = "$source>$target"
        synchronized(lock) {
            if (!backgroundRequested.add(key)) return
        }
        Thread({
            val ok = downloadTagSet(requiredTags(source, target), 25_000L)
            synchronized(lock) {
                readyCache["$source>$target"] = ReadyStamp(SystemClock.elapsedRealtime(), ok)
                if (ok) readyCache["$target>$source"] = ReadyStamp(SystemClock.elapsedRealtime(), true)
            }
        }, "mlkit-model-download").apply { isDaemon = true }.start()
    }

    /**
     * 설정 화면의 '로컬 번역 모델 받기' 버튼용. 필요한 언어 모델을 모두 받습니다.
     * 영어는 SDK에 들어 있어 건너뜁니다.
     */
    fun downloadLanguages(codes: Collection<String>, timeoutMs: Long): Boolean {
        val tags = LinkedHashSet<String>()
        for (code in codes) {
            val tag = LanguageCatalog.mlKitTag(code)
            if (tag.isNotEmpty() && tag != TranslateLanguage.ENGLISH) tags.add(tag)
        }
        if (tags.isEmpty()) return true
        val ok = downloadTagSet(tags, timeoutMs)
        synchronized(lock) { readyCache.clear(); backgroundRequested.clear() }
        return ok
    }

    private fun isReadyTag(source: String, target: String): Boolean {
        val key = "$source>$target"
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val stamp = readyCache[key]
            if (stamp != null && now - stamp.at in 0..READY_TTL_MS) return stamp.ready
        }
        val downloaded = downloadedTags()
        val ready = requiredTags(source, target).all { it in downloaded }
        synchronized(lock) { readyCache[key] = ReadyStamp(now, ready) }
        return ready
    }

    private fun requiredTags(source: String, target: String): Set<String> =
        setOf(source, target) - TranslateLanguage.ENGLISH

    private fun downloadedTags(): Set<String> = runCatching {
        Tasks.await(
            RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java),
            CHECK_TIMEOUT_MS,
            TimeUnit.MILLISECONDS
        ).map { it.language }.toSet()
    }.getOrNull() ?: emptySet()

    private fun downloadTagSet(tags: Set<String>, timeoutMs: Long): Boolean {
        if (tags.isEmpty()) return true
        val downloaded = downloadedTags()
        val missing = tags - downloaded
        if (missing.isEmpty()) return true
        val perLanguageTimeout = (timeoutMs / missing.size).coerceAtLeast(5_000L)
        val manager = RemoteModelManager.getInstance()
        var allOk = true
        for (tag in missing) {
            val model = TranslateRemoteModel.Builder(tag).build()
            val result = runCatching {
                Tasks.await(
                    manager.download(model, DownloadConditions.Builder().build()),
                    perLanguageTimeout,
                    TimeUnit.MILLISECONDS
                )
            }
            if (result.isFailure) allOk = false
        }
        return allOk
    }

    private fun clientFor(source: String, target: String): MlKitTranslator? {
        val key = "$source>$target"
        synchronized(lock) { clients[key]?.let { return it } }
        return try {
            val sourceLanguage = TranslateLanguage.fromLanguageTag(source) ?: return null
            val targetLanguage = TranslateLanguage.fromLanguageTag(target) ?: return null
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceLanguage)
                .setTargetLanguage(targetLanguage)
                .build()
            val client = Translation.getClient(options)
            synchronized(lock) { clients[key] = client }
            client
        } catch (e: Exception) {
            null
        }
    }

    private fun invalidate(source: String, target: String) {
        synchronized(lock) {
            readyCache.remove("$source>$target")
            readyCache.remove("$target>$source")
        }
    }
}

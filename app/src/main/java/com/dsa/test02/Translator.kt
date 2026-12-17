package com.dsa.test02

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.projection.MediaProjection
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

object ProjectionHolder {
    var projection: MediaProjection? = null
    var endpoint: String = ""
}

data class TranslatedBlock(
    val rect: Rect,
    val original: String,
    val translated: String
)

object Translator {
    private val cache = mutableMapOf<String, String>()

    // 원문 위치에 번역 상자를 얹기 위해 블록 단위로 인식·번역합니다.
    fun recognizeBlocks(
        bitmap: Bitmap,
        endpoint: String,
        done: (List<TranslatedBlock>) -> Unit
    ) {
        val image = InputImage.fromBitmap(bitmap, 0)
        val recognizer = TextRecognition.getClient(
            ChineseTextRecognizerOptions.Builder().build()
        )
        recognizer.process(image)
            .addOnSuccessListener { text ->
                val blocks = text.textBlocks.mapNotNull { block ->
                    val rect = block.boundingBox ?: return@mapNotNull null
                    val body = block.text.trim()
                    if (body.isBlank()) null else rect to body
                }
                if (blocks.isEmpty()) {
                    done(emptyList())
                    return@addOnSuccessListener
                }
                thread {
                    val out = blocks.map { (rect, body) ->
                        TranslatedBlock(rect, body, translateText(body, endpoint))
                    }
                    done(out)
                }
            }
            .addOnFailureListener { done(emptyList()) }
    }

    private fun translateText(source: String, endpoint: String): String {
        cache[source]?.let { return it }
        val translated = try {
            val url = if (endpoint.isNotBlank()) {
                endpoint + "?q=" + URLEncoder.encode(source, "UTF-8") +
                    "&langpair=zh|ko"
            } else {
                "https://api.mymemory.translated.net/get?q=" +
                    URLEncoder.encode(source.take(450), "UTF-8") +
                    "&langpair=zh|ko"
            }
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            val body = conn.inputStream.bufferedReader().readText()
            JSONObject(body).optJSONObject("responseData")
                ?.optString("translatedText")?.ifBlank { null } ?: body
        } catch (e: Exception) {
            source
        }
        cache[source] = translated
        return translated
    }

    fun recognizeAndTranslate(bitmap: Bitmap, endpoint: String, done: (String) -> Unit) {
        val image = InputImage.fromBitmap(bitmap, 0)
        val recognizers = listOf(
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        )
        val results = mutableListOf<String>()
        var remaining = recognizers.size
        for (recognizer in recognizers) {
            recognizer.process(image)
                .addOnSuccessListener { text ->
                    if (text.text.isNotBlank()) results.add(text.text)
                }
                .addOnCompleteListener {
                    remaining--
                    if (remaining == 0) {
                        val merged = results.distinct().maxByOrNull { it.length } ?: ""
                        if (merged.isBlank()) {
                            done("글자를 찾지 못했습니다.")
                        } else {
                            translate(merged, endpoint, done)
                        }
                    }
                }
        }
    }

    private fun translate(source: String, endpoint: String, done: (String) -> Unit) {
        thread {
            val translated = try {
                val url = if (endpoint.isNotBlank()) {
                    endpoint + "?q=" + URLEncoder.encode(source, "UTF-8") + "&langpair=zh|ko"
                } else {
                    "https://api.mymemory.translated.net/get?q=" +
                        URLEncoder.encode(source.take(450), "UTF-8") + "&langpair=zh|ko"
                }
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                val body = conn.inputStream.bufferedReader().readText()
                JSONObject(body).optJSONObject("responseData")
                    ?.optString("translatedText")?.ifBlank { null } ?: body
            } catch (e: Exception) {
                "번역 서버 연결 실패: ${e.message}"
            }
            done("인식:\n$source\n\n번역:\n$translated")
        }
    }
}

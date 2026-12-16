package com.dsa.test02

import android.graphics.Bitmap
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

object Translator {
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

package com.dsa.test02

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * 마이크로소프트 Edge 무료 번역 호출(키·결제 없음).
 *
 * 규칙은 [EdgeTranslation]에 모아 두고, 여기서는 HTTP만 다룹니다.
 * - 여러 블록을 **한 요청(JSON 배열)** 으로 보내 왕복 횟수를 줄입니다.
 * - 과다 요청(429)·서버 오류(5xx)는 잠깐 쉬었다 다시 보내고, 그래도 한 묶음이
 *   통째로 실패하면 **반으로 쪼개 다시** 보내 한 줄 때문에 나머지가 날아가지 않게 합니다.
 * - 4xx는 바로 포기해 호출 쪽이 MyMemory 같은 다음 엔진으로 넘어가게 합니다.
 * - 결과는 입력과 같은 순서·같은 개수로 돌려주며, 실패한 자리는 null입니다.
 */
object MicrosoftEdgeTranslator {
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_ATTEMPTS = 3
    private const val MAX_SPLIT_DEPTH = 2

    /** 한 문자열 번역. 실패하면 null. */
    fun translate(text: String, source: String, target: String): String? =
        translateBatch(listOf(text), source, target).firstOrNull()

    /** 여러 문자열을 배치로 번역합니다. 돌려주는 목록은 [texts]와 같은 길이·순서입니다. */
    fun translateBatch(texts: List<String>, source: String, target: String): List<String?> {
        val results = ArrayList<String?>(texts.size)
        for (index in texts.indices) results.add(null)
        if (texts.isEmpty()) return results
        for (batch in EdgeTranslation.planBatches(texts)) {
            val payload = batch.map { texts[it] }
            val parsed = fetch(payload, source, target, depth = 0) ?: continue
            batch.forEachIndexed { position, textIndex ->
                results[textIndex] = parsed.getOrNull(position)?.trim()?.takeIf { it.isNotEmpty() }
            }
        }
        return results
    }

    /**
     * 실패하면 반으로 쪼개 다시 시도합니다(깊이 제한).
     *
     * v1.43: 제일 바깥 호출(depth = 0)의 결과를 [EdgeHealth] 에 기록합니다.
     * 연속 실패가 쌓이면 잠시(20초→최대 60초) Edge 요청을 건너뛰어 다음 무료 엔진으로
     * 바로 넘어가게 하고, 쿨다운이 끝나면 시험 호출 한 번으로 회복을 확인합니다.
     */
    private fun fetch(
        payload: List<String>,
        source: String,
        target: String,
        depth: Int
    ): List<String?>? {
        // v1.43: Edge 가 쿨다운 중이면 요청을 보내지 않고 바로 다음 엔진으로 넘깁니다.
        if (depth == 0 && !EdgeHealth.allowAttempt()) return null
        val parsed = post(payload, source, target)
        if (parsed != null) {
            if (depth == 0) EdgeHealth.onSuccess()
            return parsed
        }
        if (payload.size <= 1 || depth >= MAX_SPLIT_DEPTH) {
            if (depth == 0) EdgeHealth.onTransportFailure()
            return null
        }
        val out = ArrayList<String?>(payload.size)
        var anyPart = false
        for (half in EdgeTranslation.splitInHalf(payload)) {
            val part = fetch(half, source, target, depth + 1)
            if (part == null) {
                for (index in half.indices) out.add(null)
            } else {
                anyPart = true
                out.addAll(part)
            }
        }
        // 쪼갠 절반 중 하나라도 성공했으면 Edge 는 살아 있는 것이므로 실패로 세지 않습니다.
        if (depth == 0) {
            if (anyPart) EdgeHealth.onSuccess() else EdgeHealth.onTransportFailure()
        }
        return out
    }

    private fun post(texts: List<String>, source: String, target: String): List<String?>? {
        val body = EdgeTranslation.buildBody(texts)
        val url = EdgeTranslation.buildUrl(EdgeTranslation.DEFAULT_ENDPOINT, source, target)
        var attempt = 0
        while (attempt < MAX_ATTEMPTS) {
            attempt++
            var connection: HttpURLConnection? = null
            var retry = false
            try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "*/*")
                    // 이 헤더가 없으면 400 "Client Browser Version not supported".
                    setRequestProperty("User-Agent", EdgeTranslation.USER_AGENT)
                    setRequestProperty("Accept-Encoding", "gzip")
                }
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                if (status in 200..299) {
                    return EdgeTranslation.parseResponse(readBody(connection), texts.size)
                }
                runCatching { connection.errorStream?.close() }
                if (!EdgeTranslation.shouldRetry(status)) return null
                retry = true
            } catch (e: Exception) {
                // v1.43: 오프라인(이름 풀이 실패)·연결 거부는 다시 보내도 같으므로 바로 실패합니다.
                // 시간 초과·연결 끊김은 기존처럼 한 번 더 시도합니다.
                retry = !NetworkFailurePolicy.isImmediateFailure(e)
            } finally {
                runCatching { connection?.disconnect() }
            }
            if (!retry) return null
            if (attempt < MAX_ATTEMPTS) {
                runCatching { Thread.sleep(NetworkFailurePolicy.retryDelayMs(attempt)) }
            }
        }
        return null
    }

    private fun readBody(connection: HttpURLConnection): String {
        val stream: InputStream = connection.inputStream
        return if (connection.contentEncoding?.contains("gzip", ignoreCase = true) == true) {
            GZIPInputStream(stream).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else {
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }
}

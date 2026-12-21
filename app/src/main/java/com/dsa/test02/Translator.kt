package com.dsa.test02

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.projection.MediaProjection
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicInteger

object ProjectionHolder {
    var projection: MediaProjection? = null

    @Volatile
    var config: TranslationConfig = TranslationConfig()
}

data class TranslatedBlock(
    val rect: Rect,
    val original: String,
    val translated: String,
    /** v1.27: 캡처 비트맵에서 샘플링한 화면 맞춤 스타일(다크 카드 모드·폴백이면 null). */
    val style: AdaptiveOverlayStyle? = null,
    /** v1.29: 병합된 문단을 이루는 개별 OCR 줄 상자들(한 줄이면 비어 있음). */
    val sourceRects: List<Rect> = emptyList()
)

/** OCR이 찾은 한 줄(또는 v1.29 문단 병합으로 묶인 한 문단). rect는 넘긴 비트맵 기준 좌표입니다. */
data class RawLine(
    val text: String,
    val rect: Rect,
    /** v1.27: 이 줄 주변 색에서 계산한 화면 맞춤 스타일. */
    val style: AdaptiveOverlayStyle? = null,
    /** v1.29: 병합된 문단을 이루는 개별 OCR 줄 상자들(한 줄이면 비어 있음). */
    val sourceRects: List<Rect> = emptyList()
)

/**
 * 기기 안 OCR(ML Kit)과 번역 요청을 묶은 계층.
 *
 * - 인식기 4개(중국어·일본어·한국어·라틴)를 프로세스에 하나씩만 만들어 재사용하고,
 * - 설정한 원문 언어([LanguageCatalog.ocrKind])에 맞는 인식기만 돌립니다.
 *   v1.34: '자동'이면 중국어·일본어·한국어·라틴 인식기를 **모두 병렬로** 돌려
 *   [AutoOcrPolicy] 로 겹치는 후보를 합치고 영·중·일을 판별합니다(섞인 자막 대응).
 * - 아주 큰 화면만 [OcrInputPolicy]로 줄여 인식한 뒤 좌표를 원본으로 되돌리고,
 * - 번역은 [TranslationClient]가 캐시·병렬로 처리해 들어오는 대로 알려 줍니다.
 */
object Translator {
    private val chineseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val japaneseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }
    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private fun recognizersFor(sourceLang: String): List<TextRecognizer> =
        when (LanguageCatalog.ocrKind(sourceLang)) {
            LanguageCatalog.OcrKind.CHINESE -> listOf(chineseRecognizer)
            LanguageCatalog.OcrKind.JAPANESE -> listOf(japaneseRecognizer)
            LanguageCatalog.OcrKind.KOREAN -> listOf(koreanRecognizer)
            LanguageCatalog.OcrKind.LATIN -> listOf(latinRecognizer)
            LanguageCatalog.OcrKind.AUTO -> listOf(
                chineseRecognizer, japaneseRecognizer, koreanRecognizer, latinRecognizer
            )
        }

    private fun recognizerFor(kind: LanguageCatalog.OcrKind): TextRecognizer? = when (kind) {
        LanguageCatalog.OcrKind.CHINESE -> chineseRecognizer
        LanguageCatalog.OcrKind.JAPANESE -> japaneseRecognizer
        LanguageCatalog.OcrKind.KOREAN -> koreanRecognizer
        LanguageCatalog.OcrKind.LATIN -> latinRecognizer
        else -> null
    }

    @Volatile
    private var preloaded = false

    /**
     * v1.37: OCR 후처리 옵션(일본어 후리가나 필터·세로쓰기 문단 병합).
     * 설정 화면의 값([OcrSetting.loadOptions])을 [CaptureService]가 서비스 시작·설정 갱신 때 넣습니다.
     */
    @Volatile
    var ocrOptions: OcrParagraphMerger.Options = OcrParagraphMerger.Options()

    /** 서비스가 뜰 때 미리 모델을 올려 첫 캡처의 지연을 줄입니다. 한 번만 실행합니다. */
    fun preload() {
        if (preloaded) return
        preloaded = true
        Thread({
            runCatching {
                listOf(chineseRecognizer, japaneseRecognizer, koreanRecognizer, latinRecognizer).size
            }
            Unit
        }, "ocr-preload").start()
    }

    // ---------------------------------------------------------------- OCR

    /** '자동'일 때 함께 돌리는 인식기 순서(인식기 종류는 [recognizersFor] 와 같은 순서). */
    private val autoKinds: List<LanguageCatalog.OcrKind> = listOf(
        LanguageCatalog.OcrKind.CHINESE,
        LanguageCatalog.OcrKind.JAPANESE,
        LanguageCatalog.OcrKind.KOREAN,
        LanguageCatalog.OcrKind.LATIN
    )

    fun recognizeLines(
        bitmap: Bitmap,
        sourceLang: String,
        targetLang: String = LanguageCatalog.KO,
        onDone: (lines: List<RawLine>, elapsedMs: Long) -> Unit
    ) {
        val started = SystemClock.elapsedRealtime()
        val plan = OcrInputPolicy.target(bitmap.width, bitmap.height)
        val input = if (plan.isScaled) {
            Bitmap.createScaledBitmap(bitmap, plan.width, plan.height, true)
        } else {
            bitmap
        }
        val candidates = recognizersFor(sourceLang)
        val image = InputImage.fromBitmap(input, 0)
        fun finish(lines: List<RawLine>) {
            if (input !== bitmap) input.recycle()
            val mapped = if (plan.isScaled) {
                fun scaleRect(rect: Rect) = Rect(
                    (rect.left * plan.scaleX).toInt(),
                    (rect.top * plan.scaleY).toInt(),
                    (rect.right * plan.scaleX).toInt(),
                    (rect.bottom * plan.scaleY).toInt()
                )
                lines.map { line ->
                    RawLine(
                        line.text,
                        scaleRect(line.rect),
                        line.style,
                        line.sourceRects.map { scaleRect(it) }
                    )
                }
            } else {
                lines
            }
            onDone(mapped, SystemClock.elapsedRealtime() - started)
        }
        if (LanguageCatalog.ocrKind(sourceLang) == LanguageCatalog.OcrKind.AUTO) {
            // v1.34: 영·중·일이 섞인 화면을 놓치지 않게 네 인식기를 모두 돌려 합칩니다.
            recognizeAuto(candidates, autoKinds, image, targetLang) { lines -> finish(lines) }
        } else {
            tryRecognize(candidates, 0, image) { text -> finish(toLines(text)) }
        }
    }

    // ---------------------------------------------------- v1.35 동영상 자막 OCR

    /** 인식기 종류를 함께 들고 다니는 OCR 줄(Sticky 선택용). */
    internal data class KindLine(val line: RawLine, val kind: LanguageCatalog.OcrKind)

    /**
     * v1.35: 지정한 종류의 인식기들만 병렬로 돌려 RawLine 후보를 모읍니다.
     * 모두 끝나면 한 번 부릅니다(실패한 인식기는 빈 결과로 셉니다).
     */
    private fun recognizeKinds(
        kinds: List<LanguageCatalog.OcrKind>,
        image: InputImage,
        onDone: (List<KindLine>) -> Unit
    ) {
        val active = kinds.mapNotNull { kind -> recognizerFor(kind)?.let { kind to it } }
        if (active.isEmpty()) {
            onDone(emptyList())
            return
        }
        val total = active.size
        val texts = arrayOfNulls<Text>(total)
        val remaining = AtomicInteger(total)
        fun finish() {
            if (remaining.decrementAndGet() != 0) return
            val out = ArrayList<KindLine>()
            for (i in 0 until total) {
                val kind = active[i].first
                for (line in toLines(texts[i])) out.add(KindLine(line, kind))
            }
            onDone(out)
        }
        for (i in 0 until total) {
            var settled = false
            val task = runCatching { active[i].second.process(image) }.getOrNull()
            if (task == null) {
                finish()
                continue
            }
            task.addOnSuccessListener { text ->
                if (!settled) {
                    settled = true
                    texts[i] = text
                    finish()
                }
            }.addOnFailureListener {
                if (!settled) {
                    settled = true
                    finish()
                }
            }
        }
    }

    /**
     * 인식기 종류가 붙은 후보들을 [AutoOcrPolicy.selectDetailed]로 고릅니다.
     * v1.39: 동영상 자막 모드에서는 OCR 입력 크기([frameWidth]×[frameHeight])를 넘겨
     * 화면 모서리의 작은 워터마크(`Jable.tv`, `IPPA 010054` 등)를 후보에서 뺍니다.
     */
    private fun selectKindLines(
        kindLines: List<KindLine>,
        targetLang: String,
        frameWidth: Int = 0,
        frameHeight: Int = 0,
        offsetX: Int = 0,
        offsetY: Int = 0
    ): Pair<List<KindLine>, AutoOcrPolicy.Selection> {
        val candidates = kindLines.mapIndexed { index, kl ->
            AutoOcrPolicy.Candidate(
                id = index,
                text = kl.line.text,
                left = kl.line.rect.left + offsetX,
                top = kl.line.rect.top + offsetY,
                right = kl.line.rect.right + offsetX,
                bottom = kl.line.rect.bottom + offsetY,
                kind = kl.kind
            )
        }
        val selection = AutoOcrPolicy.selectDetailed(candidates, targetLang, frameWidth, frameHeight)
        val picked = selection.lines.mapNotNull { kindLines.getOrNull(it.id) }
        return picked to selection
    }

    /**
     * v1.35: 동영상 자막 모드 전용 OCR.
     *
     * - 한국어 인식기는 빼고 영·중·일 3종만 씁니다([StickyOcrPolicy.kinds]).
     * - [StickyOcrPolicy]가 직전 성공 인식기 하나만 먼저 돌리라고 하면 그 하나만 돌리고,
     *   결과가 자막으로 받아들여지면(빈 결과가 아니고 글자 종류가 맞음) 다른 인식기 없이 바로 돌려줍니다.
     *   아니면 나머지 2종을 병렬 폴백으로 돌려 합쳐 고릅니다.
     * - 프로브 회차에는 3종을 모두 병렬로 돌립니다.
     * - [OcrInputPolicy.targetVideo]로 픽셀 수를 제한해 큰 화면에서도 인식 시간을 줄입니다.
     */
    fun recognizeVideoLines(
        bitmap: Bitmap,
        targetLang: String,
        sticky: StickyOcrPolicy,
        areaMode: String = VideoAutoPolicy.AREA_SUBTITLE,
        sourceLang: String = LanguageCatalog.AUTO,
        fullFrameWidth: Int = 0,
        fullFrameHeight: Int = 0,
        cropOffsetX: Int = 0,
        cropOffsetY: Int = 0,
        onDone: (lines: List<RawLine>, elapsedMs: Long) -> Unit
    ) {
        val started = SystemClock.elapsedRealtime()
        val plan = OcrInputPolicy.targetVideo(bitmap.width, bitmap.height, areaMode)
        val input = if (plan.isScaled) {
            Bitmap.createScaledBitmap(bitmap, plan.width, plan.height, true)
        } else {
            bitmap
        }
        val image = InputImage.fromBitmap(input, 0)
        val wmFullWidth = if (fullFrameWidth > 0) {
            if (plan.isScaled) (fullFrameWidth / plan.scaleX).toInt() else fullFrameWidth
        } else plan.width
        val wmFullHeight = if (fullFrameHeight > 0) {
            if (plan.isScaled) (fullFrameHeight / plan.scaleY).toInt() else fullFrameHeight
        } else plan.height
        val wmOffsetX = if (fullFrameWidth > 0 && plan.isScaled) (cropOffsetX / plan.scaleX).toInt() else cropOffsetX
        val wmOffsetY = if (fullFrameHeight > 0 && plan.isScaled) (cropOffsetY / plan.scaleY).toInt() else cropOffsetY
        fun finish(picked: List<KindLine>) {
            if (input !== bitmap) input.recycle()
            val lines = picked.map { it.line }
            val mapped = if (plan.isScaled) {
                fun scaleRect(rect: Rect) = Rect(
                    (rect.left * plan.scaleX).toInt(),
                    (rect.top * plan.scaleY).toInt(),
                    (rect.right * plan.scaleX).toInt(),
                    (rect.bottom * plan.scaleY).toInt()
                )
                lines.map { line ->
                    RawLine(
                        line.text,
                        scaleRect(line.rect),
                        line.style,
                        line.sourceRects.map { scaleRect(it) }
                    )
                }
            } else {
                lines
            }
            onDone(mapped, SystemClock.elapsedRealtime() - started)
        }
        // 사용자가 원문 언어를 명시했으면 Sticky/자동감지 대신 해당 인식기 하나만 실행합니다.
        val explicitSource = LanguageCatalog.normalizeSource(sourceLang)
        if (explicitSource != LanguageCatalog.AUTO) {
            val explicitKind = LanguageCatalog.ocrKind(explicitSource)
            recognizeKinds(listOf(explicitKind), image) { flat ->
                val (picked, _) = selectKindLines(flat, targetLang, wmFullWidth, wmFullHeight, wmOffsetX, wmOffsetY)
                finish(picked)
            }
            return
        }
        fun probeAll() {
            recognizeKinds(sticky.kinds, image) { flat ->
                val (picked, selection) = selectKindLines(flat, targetLang, wmFullWidth, wmFullHeight, wmOffsetX, wmOffsetY)
                sticky.onSelected(selection.winnerKind, selection.kindsPresent)
                finish(picked)
            }
        }
        when (sticky.beginRun()) {
            StickyOcrPolicy.Step.PROBE_ALL -> probeAll()
            StickyOcrPolicy.Step.STICKY_FIRST -> {
                val primary = sticky.stickyKind
                if (primary == null) {
                    probeAll()
                } else {
                    recognizeKinds(listOf(primary), image) { primaryFlat ->
                        val primaryTexts = primaryFlat.map { it.line.text }
                        // 중국어 Sticky 상태에서 짧은 순수 한자만 잡히면 일본어 한자 자막일 수 있어 함께 확인합니다.
                        val joined = primaryTexts.joinToString("")
                        val hanCount = joined.count { it in '\u3400'..'\u9FFF' }
                        val ambiguousHan = primary == LanguageCatalog.OcrKind.CHINESE &&
                            hanCount in 1..6 &&
                            joined.none { it in '\u3040'..'\u30FF' || it in '\uAC00'..'\uD7AF' }
                        if (!ambiguousHan && sticky.acceptsPrimary(primary, primaryTexts)) {
                            val (primaryPicked, _) = selectKindLines(
                                primaryFlat, targetLang, wmFullWidth, wmFullHeight, wmOffsetX, wmOffsetY
                            )
                            sticky.onStickyAccepted(primary)
                            finish(primaryPicked)
                        } else {
                            recognizeKinds(sticky.fallbackKinds(), image) { otherFlat ->
                                val (picked, selection) = selectKindLines(
                                    primaryFlat + otherFlat, targetLang, wmFullWidth, wmFullHeight, wmOffsetX, wmOffsetY
                                )
                                sticky.onSelected(selection.winnerKind, selection.kindsPresent)
                                finish(picked)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * v1.34: '자동' 모드 — 중국어·일본어·한국어·라틴 인식기를 모두 돌린 뒤
     * [AutoOcrPolicy.select] 로 겹치는 후보를 하나만 남기고 타겟 언어·노이즈를 걸러 돌려줍니다.
     * 모든 인식기가 끝나야 한 번 부릅니다.
     */
    private fun recognizeAuto(
        candidates: List<TextRecognizer>,
        kinds: List<LanguageCatalog.OcrKind>,
        image: InputImage,
        targetLang: String,
        onDone: (List<RawLine>) -> Unit
    ) {
        val total = candidates.size
        if (total == 0) {
            onDone(emptyList())
            return
        }
        val texts = arrayOfNulls<Text>(total)
        val remaining = AtomicInteger(total)
        fun finish() {
            if (remaining.decrementAndGet() != 0) return
            val flat = ArrayList<RawLine>()
            val flatKinds = ArrayList<LanguageCatalog.OcrKind>()
            for (i in 0 until total) {
                val lines = toLines(texts[i])
                val kind = kinds.getOrElse(i) { LanguageCatalog.OcrKind.AUTO }
                for (line in lines) {
                    flat.add(line)
                    flatKinds.add(kind)
                }
            }
            val policyCandidates = flat.mapIndexed { index, line ->
                AutoOcrPolicy.Candidate(
                    id = index,
                    text = line.text,
                    left = line.rect.left,
                    top = line.rect.top,
                    right = line.rect.right,
                    bottom = line.rect.bottom,
                    kind = flatKinds[index]
                )
            }
            val picked = AutoOcrPolicy.select(policyCandidates, targetLang)
            onDone(picked.map { flat[it.id] })
        }
        for (i in 0 until total) {
            var settled = false
            val task = runCatching { candidates[i].process(image) }.getOrNull()
            if (task == null) {
                finish()
                continue
            }
            task.addOnSuccessListener { text ->
                if (!settled) {
                    settled = true
                    texts[i] = text
                    finish()
                }
            }.addOnFailureListener {
                if (!settled) {
                    settled = true
                    finish()
                }
            }
        }
    }

    fun recognizeText(
        bitmap: Bitmap,
        sourceLang: String,
        targetLang: String = LanguageCatalog.KO,
        onDone: (text: String, elapsedMs: Long) -> Unit
    ) {
        if (LanguageCatalog.ocrKind(sourceLang) == LanguageCatalog.OcrKind.AUTO) {
            // v1.34: 자동은 병합된 줄을 줄바꿈으로 이어 전체 화면 번역문을 만듭니다.
            recognizeLines(bitmap, sourceLang, targetLang) { lines, elapsed ->
                onDone(lines.joinToString("\n") { it.text }, elapsed)
            }
            return
        }
        val started = SystemClock.elapsedRealtime()
        val plan = OcrInputPolicy.target(bitmap.width, bitmap.height)
        val input = if (plan.isScaled) {
            Bitmap.createScaledBitmap(bitmap, plan.width, plan.height, true)
        } else {
            bitmap
        }
        val candidates = recognizersFor(sourceLang)
        tryRecognizeText(candidates, 0, InputImage.fromBitmap(input, 0)) { text ->
            if (input !== bitmap) input.recycle()
            onDone(text, SystemClock.elapsedRealtime() - started)
        }
    }

    private fun tryRecognize(
        candidates: List<TextRecognizer>,
        index: Int,
        image: InputImage,
        done: (Text?) -> Unit
    ) {
        if (index >= candidates.size) {
            done(null)
            return
        }
        var settled = false
        // v1.33: process() 가 동기 예외를 던져도(닫힌 인식기 등) 다음 후보로 넘어가게 감쌉니다.
        val task = runCatching { candidates[index].process(image) }.getOrElse {
            tryRecognize(candidates, index + 1, image, done)
            return
        }
        task
            .addOnSuccessListener { text ->
                if (settled) return@addOnSuccessListener
                settled = true
                if (toLines(text).isNotEmpty()) done(text) else tryRecognize(candidates, index + 1, image, done)
            }
            .addOnFailureListener {
                if (settled) return@addOnFailureListener
                settled = true
                tryRecognize(candidates, index + 1, image, done)
            }
    }

    private fun tryRecognizeText(
        candidates: List<TextRecognizer>,
        index: Int,
        image: InputImage,
        done: (String) -> Unit
    ) {
        if (index >= candidates.size) {
            done("")
            return
        }
        var settled = false
        val task = runCatching { candidates[index].process(image) }.getOrElse {
            tryRecognizeText(candidates, index + 1, image, done)
            return
        }
        task
            .addOnSuccessListener { text ->
                if (settled) return@addOnSuccessListener
                settled = true
                val body = text.text.trim()
                if (body.length >= 2) done(body) else tryRecognizeText(candidates, index + 1, image, done)
            }
            .addOnFailureListener {
                if (settled) return@addOnFailureListener
                settled = true
                tryRecognizeText(candidates, index + 1, image, done)
            }
    }

    /**
     * v1.29: ML Kit `TextBlock`/`Line` 목록을 [OcrParagraphMerger] 로 문단 단위로 병합합니다.
     * 병합된 줄은 합집합 rect 와 개별 줄 상자(sourceRects)를 함께 들고 나갑니다.
     * v1.37: 일본어 후리가나 필터·세로쓰기 문단 병합 옵션([ocrOptions])을 적용합니다.
     */
    internal fun toLines(text: Text?): List<RawLine> {
        if (text == null) return emptyList()
        val input = ArrayList<OcrParagraphMerger.Line>()
        for ((blockIndex, block) in text.textBlocks.withIndex()) {
            val lines = block.lines
            if (lines.isEmpty()) {
                val box = block.boundingBox
                val body = block.text.trim()
                if (box != null && body.isNotEmpty() && box.height() >= 6 && box.width() >= 6 &&
                    !AutoOcrPolicy.isLikelyOcrNoise(body)
                ) {
                    input.add(
                        OcrParagraphMerger.Line(
                            body, box.left, box.top, box.right, box.bottom, blockIndex
                        )
                    )
                }
                continue
            }
            for (line in lines) {
                val box = line.boundingBox ?: continue
                val body = line.text.trim()
                if (body.isEmpty()) continue
                if (box.width() < 6 || box.height() < 6) continue
                // v1.38: 문단으로 합치기 전에 라틴 OCR 깨짐 노이즈 줄(예: `TIN2-OE-OE5`, `o EM|CH,`)을 먼저 버립니다.
                // v1.39: CJK 배경 오인식(`128 … 0}`)·기형 기호 줄도 여기서 먼저 버립니다.
                // 그래야 노이즈가 옆의 정상 자막과 한 문단으로 묶여 살아남지 않습니다.
                if (AutoOcrPolicy.isLikelyOcrNoise(body)) continue
                input.add(
                    OcrParagraphMerger.Line(
                        body, box.left, box.top, box.right, box.bottom, blockIndex
                    )
                )
            }
        }
        val out = ArrayList<RawLine>()
        for (paragraph in OcrParagraphMerger.merge(input, ocrOptions)) {
            val sources = if (paragraph.parts.size > 1) {
                paragraph.parts.map { part -> Rect(part.left, part.top, part.right, part.bottom) }
            } else {
                emptyList()
            }
            out.add(
                RawLine(
                    paragraph.text,
                    Rect(paragraph.left, paragraph.top, paragraph.right, paragraph.bottom),
                    sourceRects = sources
                )
            )
        }
        return out.distinctBy { it.text + "@" + it.rect.left + "," + it.rect.top }
    }

    // ---------------------------------------------------------- Translation

    /**
     * 블록들을 병렬로 번역하고 결과가 나오는 대로 [onUpdate]로 알려 줍니다.
     * 캐시에 있는 블록은 첫 콜백에 바로 들어갑니다.
     */
    fun translateBlocks(
        lines: List<RawLine>,
        config: TranslationConfig,
        onUpdate: (blocks: List<TranslatedBlock>, failures: Int) -> Unit,
        onDone: (blocks: List<TranslatedBlock>, failures: Int, elapsedMs: Long) -> Unit
    ) {
        val started = SystemClock.elapsedRealtime()
        if (lines.isEmpty()) {
            onDone(emptyList(), 0, 0L)
            return
        }
        val results = arrayOfNulls<String>(lines.size)
        val lock = Any()
        var failures = 0
        var remaining = 0

        val pendingTexts = ArrayList<String>(lines.size)
        val pendingIndexes = ArrayList<Int>(lines.size)
        for (index in lines.indices) {
            val hit = TranslationClient.cached(lines[index].text, config)
            if (hit != null) {
                results[index] = hit
            } else {
                pendingTexts.add(lines[index].text)
                pendingIndexes.add(index)
            }
        }

        fun snapshot(): List<TranslatedBlock> {
            val out = ArrayList<TranslatedBlock>(lines.size)
            for (index in lines.indices) {
                val translated = results[index] ?: continue
                // v1.38: 빈 번역문은 오버레이 상자로 그리지 않습니다.
                if (translated.isBlank()) continue
                out.add(
                    TranslatedBlock(
                        lines[index].rect,
                        lines[index].text,
                        translated,
                        lines[index].style,
                        lines[index].sourceRects
                    )
                )
            }
            return out
        }

        if (pendingTexts.isEmpty()) {
            onDone(snapshot(), 0, SystemClock.elapsedRealtime() - started)
            return
        }

        if (results.any { it != null }) onUpdate(snapshot(), 0)
        remaining = pendingTexts.size

        TranslationClient.dispatch(pendingTexts, config) { indexInPending, translated ->
            val blockIndex = pendingIndexes[indexInPending]
            val snapshotNow: List<TranslatedBlock>
            val failuresNow: Int
            val finished: Boolean
            synchronized(lock) {
                if (translated == null) failures++ else results[blockIndex] = translated
                remaining--
                snapshotNow = snapshot()
                failuresNow = failures
                finished = remaining <= 0
            }
            if (finished) {
                onDone(snapshotNow, failuresNow, SystemClock.elapsedRealtime() - started)
            } else {
                onUpdate(snapshotNow, failuresNow)
            }
        }
    }

    /**
     * 전체 화면 글자를 한 번에 번역합니다(조각내어 순서대로).
     * v1.37: 원문 전체를 먼저 [TextProtectionPolicy] 로 보호(URL·숫자·날짜·용어집)한 뒤
     * 그 마스킹 문자열을 조각내어 번역하고, 마지막에 한 번에 원복합니다. 그래서 조각 경계가
     * URL·플레이스홀더 한가운데를 갈라도 보호가 깨지지 않습니다.
     */
    fun translateText(
        text: String,
        config: TranslationConfig,
        onDone: (translated: String, elapsedMs: Long) -> Unit
    ) {
        val started = SystemClock.elapsedRealtime()
        Thread({
            // v1.41: 자동 감지는 짧은 라틴 라벨 가드([AutoLanguageGuard])를 거칩니다.
            if (AutoLanguageGuard.resolve(config.sourceLang, text) == config.targetLang) {
                onDone(text, SystemClock.elapsedRealtime() - started)
                return@Thread
            }
            val glossary = if (GlossaryHolder.enabled) GlossaryHolder.glossary else null
            val prepared = TextProtectionPolicy.prepare(text, glossary)
            val source = AutoLanguageGuard.resolve(config.sourceLang, text)
            val chunks = mergeOpenPlaceholderChunks(TextChunker.chunk(prepared.masked))
            val builder = StringBuilder()
            var failed = 0
            var attempted = 0
            for (chunk in chunks) {
                val trimmed = chunk.trim()
                if (trimmed.isEmpty()) {
                    builder.append(chunk)
                    continue
                }
                if (!TextProtectionPolicy.containsTranslatableLetters(chunk, prepared.marker)) {
                    // 플레이스홀더뿐인 조각은 번역 요청 없이 그대로 둡니다(마지막 원복에서 값이 채워짐).
                    builder.append(chunk)
                    continue
                }
                attempted++
                val translated = TranslationClient.requestMasked(trimmed, config, source)
                if (translated == null) {
                    failed++
                    builder.append(chunk)
                } else {
                    builder.append(translated)
                }
            }
            val body = if (attempted > 0 && failed == attempted) {
                "번역 서버 연결 실패\n\n$text"
            } else {
                TextProtectionPolicy.restore(builder.toString(), prepared).text
            }
            onDone(body, SystemClock.elapsedRealtime() - started)
        }, "translate-full").start()
    }

    /** v1.37: 조각 경계가 플레이스홀더 한가운데를 갈랐으면 다음 조각과 이어 붙입니다. */
    private fun mergeOpenPlaceholderChunks(chunks: List<String>): List<String> {
        if (chunks.size <= 1) return chunks
        val merged = ArrayList<String>(chunks.size)
        for (chunk in chunks) {
            if (merged.isNotEmpty() && endsWithOpenPlaceholder(merged[merged.size - 1])) {
                merged[merged.size - 1] = merged[merged.size - 1] + chunk
            } else {
                merged.add(chunk)
            }
        }
        return merged
    }

    private fun endsWithOpenPlaceholder(text: String): Boolean {
        if (text.length > 512) {
            // 450자 조각 + 플레이스홀더 몇 개를 넘어설 정도로 이어진 경우는 더 붙이지 않습니다.
            return false
        }
        val tail = text.takeLast(16)
        return Regex("\\[[\\[#\\s0-9]*$").containsMatchIn(tail)
    }
}

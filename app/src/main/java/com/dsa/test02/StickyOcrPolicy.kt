package com.dsa.test02

/**
 * v1.35: 동영상 자막 OCR의 Sticky(직전 성공 인식기 우선) 전략 — 순수 규칙.
 *
 * 동영상 자막은 한 영상 안에서 같은 언어가 연속으로 나오는 경우가 대부분입니다.
 * v1.34는 매 프레임마다 중국어·일본어·한국어·라틴 인식기 4개를 **모두** 돌렸습니다.
 * v1.35는
 * 1. 한국어 인식기를 빼고 [VideoAutoPolicy.VIDEO_OCR_KINDS](중국어·일본어·라틴) 3종만 씁니다.
 * 2. 처음(또는 직전 성공이 없을 때)과 [probeEvery] 회차마다, 그리고 한 화면에 두 언어가
 *    섞여 보일 때([mixedScript])는 3종을 **병렬로 모두** 돌려 프로브합니다([Step.PROBE_ALL]).
 * 3. 그 밖에는 직전에 성공한 인식기 **하나만** 먼저 돌립니다([Step.STICKY_FIRST]).
 *    그 결과가 자막으로 받아들여지면([acceptsPrimary]) 추가 인식기 없이 바로 번역으로 넘깁니다.
 * 4. 직전 인식기 결과가 비었거나 글자 종류가 바뀐 듯하면(예: 일본어 sticky인데 가나가 사라지고
 *    한자만 잡힘) 나머지 2종을 병렬 폴백으로 돌려([fallbackKinds]) 다시 고릅니다.
 * 5. 폴백·프로브에서 고른 글자는 [onSelected]로 sticky를 갱신합니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V135LogicTest])로 검증합니다.
 */
class StickyOcrPolicy(
    val kinds: List<LanguageCatalog.OcrKind> = VideoAutoPolicy.VIDEO_OCR_KINDS,
    val probeEvery: Int = VideoAutoPolicy.STICKY_PROBE_EVERY
) {
    /** 이번 회차에 어떤 인식기를 돌릴지. */
    enum class Step {
        /** 3종을 병렬로 모두 돌려 프로브합니다. */
        PROBE_ALL,

        /** 직전에 성공한 인식기 하나만 먼저 돌립니다. */
        STICKY_FIRST
    }

    /** 직전에 성공한 인식기. 아직 없으면 null. */
    @Volatile
    var stickyKind: LanguageCatalog.OcrKind? = null
        private set

    /** 한 화면에서 두 가지 이상의 인식기 후보가 함께 남았을 때(이중 자막 등). */
    @Volatile
    var mixedScript: Boolean = false
        private set

    /** 직전 프로브 이후 sticky 인식기만 돌린 연속 성공 횟수. */
    var stickyRuns: Int = 0
        private set

    var probeCount: Int = 0
        private set

    var stickyCount: Int = 0
        private set

    @Synchronized
    fun reset() {
        stickyKind = null
        mixedScript = false
        stickyRuns = 0
        probeCount = 0
        stickyCount = 0
    }

    /**
     * OCR 회차를 시작할 때 부릅니다.
     * 처음·프로브 차례·이중 자막이면 [Step.PROBE_ALL], 아니면 [Step.STICKY_FIRST].
     */
    @Synchronized
    fun beginRun(): Step {
        val current = stickyKind
        if (current == null || mixedScript || stickyRuns >= probeEvery) {
            if (current != null) probeCount++
            stickyRuns = 0
            return Step.PROBE_ALL
        }
        stickyRuns++
        stickyCount++
        return Step.STICKY_FIRST
    }

    /** 직전 sticky 인식기를 먼저 돌린 결과([texts])가 이 자막으로 받아들여지는지. */
    fun acceptsPrimary(kind: LanguageCatalog.OcrKind, texts: List<String>): Boolean {
        if (kind !in kinds) return false
        val meaningful = texts.filter { AutoOcrPolicy.isMeaningful(it) }
        if (meaningful.isEmpty()) return false
        val joined = meaningful.joinToString("\n")
        // v1.41: 짧은 라틴 라벨이 희귀 언어로 오판되지 않도록 공통 가드를 거칩니다.
        val detected = AutoLanguageGuard.resolve(LanguageCatalog.AUTO, joined)
        return detected == expectedLanguage(kind)
    }

    /** sticky에서 빠진 나머지 인식기들(병렬 폴백용). */
    fun fallbackKinds(): List<LanguageCatalog.OcrKind> {
        val primary = stickyKind ?: return kinds
        return kinds.filter { it != primary }
    }

    /**
     * 프로브·폴백에서 고른 결과를 반영합니다.
     * [winnerKind]가 null이면(빈 화면) sticky는 그대로 두고 이중 자막 표시만 풉니다.
     */
    @Synchronized
    fun onSelected(winnerKind: LanguageCatalog.OcrKind?, presentKinds: Set<LanguageCatalog.OcrKind>) {
        if (winnerKind != null && winnerKind in kinds) {
            stickyKind = winnerKind
        }
        mixedScript = presentKinds.count { it in kinds } > 1
    }

    /** 직전 인식기 하나만 돌린 결과가 받아들여졌을 때(추가 폴백 없음). */
    @Synchronized
    fun onStickyAccepted(kind: LanguageCatalog.OcrKind) {
        if (kind in kinds) stickyKind = kind
    }

    companion object {
        fun expectedLanguage(kind: LanguageCatalog.OcrKind): String = when (kind) {
            LanguageCatalog.OcrKind.CHINESE -> LanguageCatalog.ZH
            LanguageCatalog.OcrKind.JAPANESE -> LanguageCatalog.JA
            LanguageCatalog.OcrKind.LATIN -> LanguageCatalog.EN
            LanguageCatalog.OcrKind.KOREAN -> LanguageCatalog.KO
            else -> LanguageCatalog.AUTO
        }
    }
}

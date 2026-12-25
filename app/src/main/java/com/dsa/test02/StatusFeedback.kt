package com.dsa.test02

/**
 * v1.43: 화면 아래 상태 필(`showStatus`)의 색을 문구의 의미에 맞추는 순수 규칙.
 *
 * v1.33~v1.42까지 상태 필은 늘 같은 하늘색 점·같은 테두리였습니다. 그래서 "번역이 실패했습니다"
 * 와 "방금 번역을 다시 표시했습니다" 가 같은 색으로 보여 한눈에 구분되지 않았습니다.
 * 이제 문구를 보고
 * - 실패·오류 → 코랄(빨강)
 * - 진행 중(…중) → 호박(노랑)
 * - 주의·안내 필요(없습니다·필요·허용해 주세요) → 호박
 * - 완료·성공(했습니다·완료·켜짐·표시) → 초록
 * - 그 밖의 일반 안내 → 하늘
 * 로 점과 테두리 색을 바꿉니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V143LogicTest])로 검증합니다.
 */
object StatusFeedback {
    enum class Kind { INFO, WORKING, SUCCESS, WARN, ERROR }

    /** 문구의 뜻으로 상태 종류를 고릅니다. 우선순위: 오류 → 진행 중 → 주의 → 완료 → 안내. */
    fun kindOf(message: String): Kind {
        val text = message.trim()
        if (text.isEmpty()) return Kind.INFO
        if (containsAny(text, ERROR_WORDS)) return Kind.ERROR
        if (containsAny(text, WORKING_WORDS)) return Kind.WORKING
        if (containsAny(text, WARN_WORDS)) return Kind.WARN
        if (containsAny(text, SUCCESS_WORDS)) return Kind.SUCCESS
        return Kind.INFO
    }

    /** 상태 점 색. 기존 팔레트(하늘·호박·초록·코랄)를 그대로 씁니다. */
    fun dotColor(kind: Kind): Int = when (kind) {
        Kind.INFO -> FloatingUiSpec.COL_SKY
        Kind.WORKING -> FloatingUiSpec.COL_WORKING
        Kind.SUCCESS -> FloatingUiSpec.COL_READY
        Kind.WARN -> FloatingUiSpec.COL_WORKING
        Kind.ERROR -> FloatingUiSpec.COL_CORAL
    }

    /** 상태 필의 얇은 테두리 색(점 색과 같은 계열, 반투명). */
    fun borderColor(kind: Kind): Int = when (kind) {
        Kind.INFO -> 0x4DFFFFFF
        Kind.WORKING -> 0x88FFC24B.toInt()
        Kind.SUCCESS -> 0x883DDC97.toInt()
        Kind.WARN -> 0x88FFC24B.toInt()
        Kind.ERROR -> 0x88FF6B6B.toInt()
    }

    /** 접근성·테스트용 짧은 이름. */
    fun label(kind: Kind): String = when (kind) {
        Kind.INFO -> "안내"
        Kind.WORKING -> "작업 중"
        Kind.SUCCESS -> "완료"
        Kind.WARN -> "주의"
        Kind.ERROR -> "오류"
    }

    private val ERROR_WORDS = listOf(
        "실패", "오류", "못했습니다", "못해", "연결하지 못", "사용할 수 없", "잘못"
    )
    private val WORKING_WORDS = listOf(
        "중...", "중…", "중입니다", "번역 중", "인식 중", "확인 중", "다운로드 중", "처리 중", "준비 중"
    )
    private val WARN_WORDS = listOf(
        "없습니다", "필요", "허용해 주세요", "꺼 주세요", "대기", "꺼짐", "비어 있", "쉬는 중"
    )
    private val SUCCESS_WORDS = listOf(
        "했습니다", "완료", "켜짐", "표시", "복사", "저장", "유지", "적용"
    )

    private fun containsAny(text: String, words: List<String>): Boolean = words.any { text.contains(it) }
}

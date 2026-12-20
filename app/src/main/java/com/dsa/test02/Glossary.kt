package com.dsa.test02

import android.content.SharedPreferences

/**
 * v1.37: 기기 안 로컬 용어집 항목 — 원문 용어 → 고정 번역어.
 */
data class GlossaryEntry(
    val source: String,
    val target: String
) {
    /** 목록에 보여 줄 한 줄: `원문 → 번역어`. */
    fun display(): String = "$source → $target"
}

/**
 * v1.37: 로컬 용어집(고유명사·게임 용어 고정 번역 사전, 순수 코틀린).
 *
 * 번역 전에 원문 용어를 플레이스홀더로 바꾸고([TextProtectionPolicy]) 번역이 끝나면
 * 등록한 고정 번역어로 원복합니다. 그래서 번역 엔진(Edge·Google·로컬 등)이 달라도
 * 같은 고유명사가 항상 같은 말로 유지됩니다.
 *
 * - 같은 원문(대소문자 무시)을 다시 넣으면 고정 번역어를 수정합니다.
 * - [encode]/[decode] 로 SharedPreferences 에 JSON 배열(`[{"s":"..","t":".."}]`)로 저장합니다.
 * - [exportText]/[fromText] 로 `원문=번역` 한 줄씩 텍스트로 내보내고 들여옵니다(JSON 도 허용).
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V137LogicTest])로 검증합니다.
 */
class Glossary(private val capacity: Int = DEFAULT_CAPACITY) {
    private val items = ArrayList<GlossaryEntry>(capacity.coerceAtLeast(1))

    val size: Int get() = items.size

    val isEmpty: Boolean get() = items.isEmpty()

    /** 등록 순서 그대로의 목록 사본. */
    fun entries(): List<GlossaryEntry> = ArrayList(items)

    /**
     * 원문 [source] 에 고정 번역어 [target] 을 추가하거나 수정합니다.
     * 둘 중 하나라도 비어 있으면 아무것도 하지 않고 `null`.
     */
    fun put(source: String, target: String): GlossaryEntry? {
        val s = source.trim()
        val t = target.trim()
        if (s.isEmpty() || t.isEmpty()) return null
        val entry = GlossaryEntry(s, t)
        val existing = items.indexOfFirst { it.source.trim().equals(s, ignoreCase = true) }
        if (existing >= 0) {
            items[existing] = entry
            return entry
        }
        items.add(entry)
        while (items.size > capacity.coerceAtLeast(1)) items.removeAt(0)
        return entry
    }

    /** 원문 [source] 의 항목을 지웁니다(대소문자 무시). */
    fun remove(source: String): Boolean {
        val s = source.trim()
        if (s.isEmpty()) return false
        val index = items.indexOfFirst { it.source.equals(s, ignoreCase = true) }
        if (index < 0) return false
        items.removeAt(index)
        return true
    }

    /** 인덱스 항목을 지웁니다. 범위 밖이면 false. */
    fun removeAt(index: Int): Boolean {
        if (index !in items.indices) return false
        items.removeAt(index)
        return true
    }

    fun clear() {
        items.clear()
    }

    /** 원문 [source] 에 등록된 고정 번역어. 없으면 null. */
    fun find(source: String): String? {
        val s = source.trim()
        if (s.isEmpty()) return null
        return items.firstOrNull { it.source.equals(s, ignoreCase = true) }?.target
    }

    /** JSON 배열 문자열로 직렬화합니다. */
    fun encode(): String {
        val out = StringBuilder()
        out.append('[')
        items.forEachIndexed { index, entry ->
            if (index > 0) out.append(',')
            out.append('{')
            out.append("\"s\":").append(MiniJson.quote(entry.source)).append(',')
            out.append("\"t\":").append(MiniJson.quote(entry.target))
            out.append('}')
        }
        out.append(']')
        return out.toString()
    }

    /** `원문=번역` 한 줄씩 텍스트로 내보냅니다. */
    fun exportText(): String = items.joinToString("\n") { "${it.source}=${it.target}" }

    companion object {
        const val DEFAULT_CAPACITY = 500

        /** JSON 문자열에서 용어집을 복원합니다. 깨졌으면 빈 용어집. */
        fun decode(json: String?, capacity: Int = DEFAULT_CAPACITY): Glossary {
            val glossary = Glossary(capacity)
            val root = MiniJson.parse(json) ?: return glossary
            val arr = when (root) {
                is Json.Arr -> root.items
                is Json.Obj -> root.arrayAt("entries")?.items ?: root.arrayAt("glossary")?.items ?: return glossary
                else -> return glossary
            }
            for (item in arr) {
                val obj = item as? Json.Obj ?: continue
                val source = (obj.stringAt("s") ?: obj.stringAt("source")).orEmpty()
                val target = (obj.stringAt("t") ?: obj.stringAt("target")).orEmpty()
                glossary.put(source, target)
            }
            return glossary
        }

        /**
         * 텍스트(한 줄에 `원문=번역`, 탭 `원문\t번역`, 화살표 `원문→번역`) 또는 JSON 배열을
         * 읽어 새 용어집으로 만듭니다. `#`/`//` 로 시작하는 줄은 주석으로 건너뜁니다.
         */
        fun fromText(text: String?, capacity: Int = DEFAULT_CAPACITY): Glossary {
            val body = text?.trim().orEmpty()
            if (body.isEmpty()) return Glossary(capacity)
            if (body.startsWith("[") || body.startsWith("{")) {
                val parsed = decode(body, capacity)
                if (!parsed.isEmpty) return parsed
            }
            val glossary = Glossary(capacity)
            for (rawLine in body.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
                val pair = splitLine(line) ?: continue
                glossary.put(pair.first, pair.second)
            }
            return glossary
        }

        private fun splitLine(line: String): Pair<String, String>? {
            val arrow = line.indexOf('→')
            if (arrow > 0) {
                val left = line.substring(0, arrow).trim()
                val right = line.substring(arrow + 1).trim()
                if (left.isNotEmpty() && right.isNotEmpty()) return left to right
            }
            val tab = line.indexOf('\t')
            val eq = line.indexOf('=')
            val at = when {
                tab >= 0 && (eq < 0 || tab < eq) -> tab
                eq >= 0 -> eq
                else -> -1
            }
            if (at <= 0) return null
            val left = line.substring(0, at).trim()
            val right = line.substring(at + 1).trim()
            if (left.isEmpty() || right.isEmpty()) return null
            return left to right
        }
    }
}

/**
 * v1.37: 용어집 SharedPreferences 저장소(기기 안 저장, 비용 0원).
 */
object GlossaryStore {
    const val PREFS = TranslationConfigStore.PREFS
    const val KEY_GLOSSARY = "glossary_json_v137"
    const val KEY_GLOSSARY_ENABLED = "glossary_enabled_v137"

    fun isEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_GLOSSARY_ENABLED, true)

    fun load(prefs: SharedPreferences): Glossary =
        Glossary.decode(prefs.getString(KEY_GLOSSARY, null))

    /** 용어집과 사용 여부를 저장하고 메모리([GlossaryHolder])에도 바로 반영합니다. */
    fun save(prefs: SharedPreferences, glossary: Glossary, enabled: Boolean = isEnabled(prefs)) {
        prefs.edit()
            .putString(KEY_GLOSSARY, glossary.encode())
            .putBoolean(KEY_GLOSSARY_ENABLED, enabled)
            .apply()
        GlossaryHolder.update(glossary, enabled)
    }

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GLOSSARY_ENABLED, enabled).apply()
        GlossaryHolder.update(load(prefs), enabled)
    }

    /** 저장된 값을 메모리 홀더로 읽어 옵니다(서비스 시작·설정 갱신 때). */
    fun sync(prefs: SharedPreferences): Glossary {
        val glossary = load(prefs)
        GlossaryHolder.update(glossary, isEnabled(prefs))
        return glossary
    }
}

/**
 * v1.37: 번역 클라이언트([TranslationClient])가 기기 안 용어집을 바로 읽게 하는 메모리 홀더.
 * 프로세스 안에서만 쓰이며, 용어집이 바뀌면 [signature]가 달라져 번역 캐시 키도 바뀝니다.
 */
object GlossaryHolder {
    @Volatile
    var glossary: Glossary = Glossary()
        private set

    @Volatile
    var enabled: Boolean = true
        private set

    @Volatile
    var revision: Long = 0L
        private set

    @Synchronized
    fun update(glossary: Glossary, enabled: Boolean) {
        this.glossary = glossary
        this.enabled = enabled
        revision++
    }

    /** 실제 번역에 적용할 용어집(꺼져 있으면 빈 용어집). */
    fun active(): Glossary = if (enabled) glossary else Glossary()

    /** 번역 캐시 키에 넣는 안정된 지문. 용어집 내용이 바뀌면 값이 달라집니다. */
    fun signature(): String =
        if (!enabled || glossary.isEmpty) "g0"
        else "g1:" + glossary.size + ":" + glossary.encode().hashCode().toString(16)

    /** 테스트용 초기화. */
    @Synchronized
    fun reset() {
        glossary = Glossary()
        enabled = true
        revision = 0L
    }
}

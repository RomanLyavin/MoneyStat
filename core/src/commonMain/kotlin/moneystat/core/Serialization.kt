package moneystat.core

// ---------------------------------------------------------------------------
// Минимальный JSON (своя реализация, без зависимостей)
// ---------------------------------------------------------------------------

sealed class JsonValue
class JsonObject(val map: Map<String, JsonValue>) : JsonValue()
class JsonArray(val list: List<JsonValue>) : JsonValue()
class JsonString(val value: String) : JsonValue()
class JsonNumber(val raw: String) : JsonValue()
class JsonBool(val value: Boolean) : JsonValue()
object JsonNull : JsonValue()

fun JsonValue.obj(): Map<String, JsonValue> = (this as? JsonObject)?.map ?: emptyMap()
fun JsonValue.arr(): List<JsonValue> = (this as? JsonArray)?.list ?: emptyList()
fun JsonValue.strOrNull(): String? = (this as? JsonString)?.value
fun JsonValue.longOrNull(): Long? = (this as? JsonNumber)?.raw?.toLongOrNull()
fun JsonValue.doubleOrNull(): Double? = (this as? JsonNumber)?.raw?.toDoubleOrNull()
fun JsonValue.boolOrNull(): Boolean? = (this as? JsonBool)?.value

object Json {

    const val MAX_DEPTH = 64

    fun escape(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append("\\u").append(c.code.toString(16).padStart(4, '0')) else sb.append(c)
            }
        }
        return sb.toString()
    }

    fun parse(text: String): JsonValue? {
        val p = Parser(text)
        p.skipWs()
        val v = p.parseValue() ?: return null
        p.skipWs()
        if (p.pos != text.length) return null
        return v
    }

    private class Parser(val s: String) {
        var pos = 0
        var depth = 0

        fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }

        fun parseValue(): JsonValue? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()?.let { JsonString(it) }
                't' -> if (match("true")) JsonBool(true) else null
                'f' -> if (match("false")) JsonBool(false) else null
                'n' -> if (match("null")) JsonNull else null
                else -> parseNumber()
            }
        }

        private fun match(word: String): Boolean {
            if (pos + word.length <= s.length && s.regionMatches(pos, word, 0, word.length)) { pos += word.length; return true }
            return false
        }

        private fun parseObject(): JsonValue? {
            if (depth >= MAX_DEPTH) return null
            depth++
            try {
                pos++
                val map = LinkedHashMap<String, JsonValue>()
                skipWs()
                if (pos < s.length && s[pos] == '}') { pos++; return JsonObject(map) }
                while (pos < s.length) {
                    skipWs()
                    val key = parseString() ?: return null
                    skipWs()
                    if (pos >= s.length || s[pos] != ':') return null
                    pos++
                    val value = parseValue() ?: return null
                    map[key] = value
                    skipWs()
                    if (pos < s.length && s[pos] == ',') { pos++; continue }
                    if (pos < s.length && s[pos] == '}') { pos++; return JsonObject(map) }
                    return null
                }
                return null
            } finally {
                depth--
            }
        }

        private fun parseArray(): JsonValue? {
            if (depth >= MAX_DEPTH) return null
            depth++
            try {
                pos++
                val list = ArrayList<JsonValue>()
                skipWs()
                if (pos < s.length && s[pos] == ']') { pos++; return JsonArray(list) }
                while (pos < s.length) {
                    val value = parseValue() ?: return null
                    list.add(value)
                    skipWs()
                    if (pos < s.length && s[pos] == ',') { pos++; continue }
                    if (pos < s.length && s[pos] == ']') { pos++; return JsonArray(list) }
                    return null
                }
                return null
            } finally {
                depth--
            }
        }

        private fun parseString(): String? {
            if (pos >= s.length || s[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos]
                when {
                    c == '"' -> { pos++; return sb.toString() }
                    c == '\\' -> {
                        pos++
                        if (pos >= s.length) return null
                        when (s[pos]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (pos + 4 >= s.length) return null
                                val hex = s.substring(pos + 1, pos + 5)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                        pos++
                    }
                    else -> { sb.append(c); pos++ }
                }
            }
            return null
        }

        private fun parseNumber(): JsonValue? {
            val start = pos
            if (pos < s.length && (s[pos] == '-' || s[pos] == '+')) pos++
            while (pos < s.length && s[pos].isDigit()) pos++
            if (pos < s.length && s[pos] == '.') { pos++; while (pos < s.length && s[pos].isDigit()) pos++ }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '-' || s[pos] == '+')) pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos == start) return null
            return JsonNumber(s.substring(start, pos))
        }
    }
}

// ---------------------------------------------------------------------------
// Сериализация Entry <-> JSON
// ---------------------------------------------------------------------------

fun entriesToJson(rows: List<Entry>): String {
    val sb = StringBuilder()
    sb.append('[')
    for ((i, r) in rows.withIndex()) { if (i > 0) sb.append(','); sb.append(entryToJson(r)) }
    sb.append(']')
    return sb.toString()
}

fun entryToJson(r: Entry): String {
    val sb = StringBuilder()
    sb.append('{')
    sb.append("\"id\":\"").append(Json.escape(r.id)).append('"')
    sb.append(",\"kind\":\"").append(r.kind.name).append('"')
    sb.append(",\"name\":\"").append(Json.escape(r.name)).append('"')
    sb.append(",\"folder\":").append(if (r.folder == null) "null" else "\"" + Json.escape(r.folder) + "\"")
    sb.append(",\"amountCents\":").append(r.amountCents)
    sb.append(",\"periodicity\":\"").append(r.periodicity.name).append('"')
    sb.append(",\"startDate\":").append(if (r.startDate == null) "null" else "\"" + r.startDate + "\"")
    sb.append(",\"hasPercent\":").append(r.hasPercent)
    sb.append(",\"annualRatePercent\":").append(r.annualRatePercent)
    sb.append(",\"accrualMode\":\"").append(r.accrualMode.name).append('"')
    sb.append(",\"endDate\":").append(if (r.endDate == null) "null" else "\"" + r.endDate + "\"")
    sb.append(",\"amountMode\":\"").append(r.amountMode.name).append('"')
    sb.append(",\"actuals\":{")
    var first = true
    for ((k, v) in r.actuals) {
        if (!first) sb.append(',')
        first = false
        sb.append('"').append(Json.escape(k)).append("\":").append(v)
    }
    sb.append('}')
    sb.append(",\"order\":").append(r.order)
    sb.append('}')
    return sb.toString()
}

fun entriesFromJson(text: String): List<Entry> {
    val root = Json.parse(text) ?: return emptyList()
    val arr = root.arr()
    val out = ArrayList<Entry>(arr.size)
    for (el in arr) {
        val m = el.obj()
        if (m.isEmpty()) continue
        val startDate = m["startDate"]?.strOrNull()?.let { SimpleDate.parse(it) }
            ?: m["percentStartDate"]?.strOrNull()?.let { SimpleDate.parse(it) }   // миграция старого формата
        // миграция: старое «termMonths» -> endDate
        val endDate = m["endDate"]?.strOrNull()?.let { SimpleDate.parse(it) }
            ?: run {
                val term = m["termMonths"]?.longOrNull()?.toInt() ?: 0
                if (term >= 1 && startDate != null) startDate.plusMonths(term) else null
            }
        out.add(
            Entry(
                id = m["id"]?.strOrNull() ?: continue,
                kind = parseEnum<Kind>(m["kind"]?.strOrNull()) ?: Kind.INCOME,
                name = m["name"]?.strOrNull() ?: "",
                folder = m["folder"]?.strOrNull()?.takeIf { it.isNotBlank() },
                amountCents = m["amountCents"]?.longOrNull() ?: 0L,
                periodicity = parseEnum<Periodicity>(m["periodicity"]?.strOrNull()) ?: Periodicity.MONTHLY,
                startDate = startDate,
                hasPercent = m["hasPercent"]?.boolOrNull() ?: false,
                annualRatePercent = m["annualRatePercent"]?.doubleOrNull() ?: 0.0,
                accrualMode = parseEnum<AccrualMode>(m["accrualMode"]?.strOrNull()) ?: AccrualMode.MONTHLY,
                endDate = endDate,
                amountMode = parseEnum<AmountMode>(m["amountMode"]?.strOrNull()) ?: AmountMode.PLANNED,
                actuals = m["actuals"]?.obj()?.entries
                    ?.mapNotNull { (k, v) -> v.longOrNull()?.let { k to it } }
                    ?.toMap() ?: emptyMap(),
                order = m["order"]?.longOrNull()?.toInt() ?: 0
            )
        )
    }
    return out
}

private inline fun <reified T : Enum<T>> parseEnum(name: String?): T? =
    name?.let { n -> enumValues<T>().firstOrNull { it.name == n } }

// ---------------------------------------------------------------------------
// CSV
// ---------------------------------------------------------------------------

val CSV_HEADER = listOf(
    "id", "kind", "name", "amountRub", "periodicity", "startDate",
    "hasPercent", "annualRatePercent", "accrualMode", "endDate", "amountMode", "actuals", "order", "folder"
)

/** Факты для CSV: "2026-12=120000;2027-01=100000". */
fun actualsToCsv(actuals: Map<String, Long>): String =
    actuals.entries.joinToString(";") { (k, v) -> "$k=$v" }

fun actualsFromCsv(s: String): Map<String, Long> {
    val out = LinkedHashMap<String, Long>()
    for (part in s.split(';')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        val key = part.substring(0, eq).trim()
        val value = part.substring(eq + 1).trim().toLongOrNull() ?: continue
        if (key.isNotEmpty()) out[key] = value
    }
    return out
}

fun entriesToCsv(rows: List<Entry>): String {
    val sb = StringBuilder()
    sb.append(CSV_HEADER.joinToString(",")).append('\n')
    for (r in rows) {
        val cols = listOf(
            r.id, r.kind.name, r.name, centsToRubString(r.amountCents), r.periodicity.name,
            r.startDate?.toString() ?: "", r.hasPercent.toString(), r.annualRatePercent.toString(),
            r.accrualMode.name, r.endDate?.toString() ?: "", r.amountMode.name, actualsToCsv(r.actuals), r.order.toString(), r.folder ?: ""
        )
        sb.append(cols.joinToString(",") { csvEscape(it) }).append('\n')
    }
    return sb.toString()
}

fun entriesFromCsv(text: String, idGen: (Int) -> String): List<Entry> {
    val rows = splitCsvRows(text)
    if (rows.isEmpty()) return emptyList()
    // поддержка старого заголовка (termMonths/percentStartDate) и нового (endDate)
    val header = rows.first().map { it.trim().lowercase() }
    val hasHeader = header.firstOrNull() == "id" || header.contains("amountrub") || header.contains("kind")
    val dataRows = if (hasHeader) rows.drop(1) else rows
    val colEnd = if (hasHeader && header.contains("enddate")) header.indexOf("enddate") else if (hasHeader && header.contains("termonths")) header.indexOf("termonths") else 9
    val colFolder = if (hasHeader && header.contains("folder")) header.indexOf("folder") else -1
    val out = ArrayList<Entry>()
    var idx = 0
    for (cols in dataRows) {
        if (cols.isEmpty() || cols.all { it.isBlank() }) continue
        fun col(i: Int): String = cols.getOrElse(i) { "" }
        val startDate = SimpleDate.parse(col(5))
        // endDate: новая колонка (enddate) ИЛИ миграция из termMonths
        val endDate = if (colEnd >= 0 && header.getOrNull(colEnd) == "enddate") SimpleDate.parse(col(colEnd))
        else {
            val term = col(colEnd).toIntOrNull() ?: 0
            if (term >= 1 && startDate != null) startDate.plusMonths(term) else null
        }
        val folder = if (colFolder >= 0) col(colFolder).ifBlank { null } else null
        out.add(
            Entry(
                id = col(0).ifBlank { idGen(idx) },
                kind = parseEnum<Kind>(col(1)) ?: Kind.INCOME,
                name = col(2),
                folder = folder,
                amountCents = parseRubToCents(col(3)) ?: 0L,
                periodicity = parseEnum<Periodicity>(col(4)) ?: Periodicity.MONTHLY,
                startDate = startDate,
                hasPercent = col(6).equals("true", ignoreCase = true) || col(6) == "1",
                annualRatePercent = col(7).replace(',', '.').toDoubleOrNull() ?: 0.0,
                accrualMode = parseEnum<AccrualMode>(col(8)) ?: AccrualMode.MONTHLY,
                endDate = endDate,
                amountMode = parseEnum<AmountMode>(col(10)) ?: AmountMode.PLANNED,
                actuals = actualsFromCsv(col(11)),
                order = col(12).toIntOrNull() ?: 0
            )
        )
        idx++
    }
    return out
}

fun centsToRubString(cents: Long): String {
    val neg = cents < 0
    val abs = if (neg) -cents else cents
    val kop = abs % 100
    return (if (neg) "-" else "") + (abs / 100) + "." + (if (kop < 10) "0$kop" else kop.toString())
}

internal fun csvEscape(s: String): String =
    if (s.contains(',') || s.contains('"') || s.contains('\n') || s.contains('\r')) "\"" + s.replace("\"", "\"\"") + "\"" else s

private fun splitCsvRows(text: String): List<List<String>> {
    val rows = ArrayList<List<String>>()
    val field = StringBuilder()
    val current = ArrayList<String>()
    var inQuotes = false
    var i = 0
    val n = text.length
    var startedRow = false

    fun endField() { current.add(field.toString()); field.clear() }
    fun endRow() { endField(); rows.add(ArrayList(current)); current.clear(); startedRow = false }

    while (i < n) {
        val c = text[i]
        startedRow = true
        if (inQuotes) {
            when {
                c == '"' -> { if (i + 1 < n && text[i + 1] == '"') { field.append('"'); i++ } else inQuotes = false }
                else -> field.append(c)
            }
        } else {
            when (c) {
                '"' -> inQuotes = true
                ',' -> endField()
                '\n' -> endRow()
                '\r' -> { }
                else -> field.append(c)
            }
        }
        i++
    }
    if (startedRow || field.isNotEmpty() || current.isNotEmpty()) endRow()
    return rows
}

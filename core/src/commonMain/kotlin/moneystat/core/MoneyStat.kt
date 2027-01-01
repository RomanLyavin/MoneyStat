package moneystat.core

import kotlin.math.round

/** Порядок по умолчанию: ручной `order`, затем доходы раньше расходов, затем по алфавиту. */
val ENTRY_ORDER: Comparator<Entry> =
    compareBy<Entry>({ it.order }, { it.kind.ordinal }, { it.name.lowercase() }, { it.id })

/** Строки в порядке отображения. */
fun sortedEntries(rows: List<Entry>): List<Entry> = rows.sortedWith(ENTRY_ORDER)

/** Папка (группа строк), поддерживает вложенность. */
data class EntryGroup(
    /** Название папки на этом уровне. */
    val name: String,
    /** Полный путь папки (например "Доходы/Вера"). */
    val path: String,
    /** Строки, относящиеся непосредственно к этой папке. */
    val rows: List<Entry>,
    /** Вложенные папки. */
    val children: List<EntryGroup> = emptyList(),
    /** Сумма папки за текущий месяц, включая вложенные (доходы − расходы, копейки). */
    val netCents: Long
)

private fun folderSegments(folder: String?): List<String> {
    val raw = folder?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    return raw.split('/').map { it.trim() }.filter { it.isNotEmpty() }
}

private fun folderDisplayPath(folder: String?): String {
    val segs = folderSegments(folder)
    return if (segs.isEmpty()) "(без папки)" else segs.joinToString("/")
}

private data class FolderNode(
    val name: String,
    val path: String,
    val rows: MutableList<Entry> = mutableListOf(),
    val children: LinkedHashMap<String, FolderNode> = linkedMapOf()
)

/**
 * Группировка строк по [Entry.folder] с поддержкой вложенности.
 * Разделитель уровней — `/` (например "Доходы/Вера").
 * Пустой/отсутствующий folder -> "(без папки)".
 * `netCents` = сумма папки за текущий месяц, включая вложенные.
 */
fun groupEntriesByFolder(rows: List<Entry>, reference: YearMonth): List<EntryGroup> {
    val rootChildren = linkedMapOf<String, FolderNode>()

    fun ensureNode(segments: List<String>): FolderNode {
        var map = rootChildren
        var node: FolderNode? = null
        var path = ""
        for (seg in segments) {
            path = if (path.isEmpty()) seg else "$path/$seg"
            val existing = map[seg]
            node = if (existing != null) existing else {
                val created = FolderNode(seg, path)
                map[seg] = created
                created
            }
            map = node.children
        }
        return node ?: FolderNode("(без папки)", "(без папки)").also { rootChildren.getOrPut("(без папки)") { it } }
    }

    for (r in sortedEntries(rows)) {
        val segs = folderSegments(r.folder)
        if (segs.isEmpty()) {
            rootChildren.getOrPut("(без папки)") { FolderNode("(без папки)", "(без папки)") }.rows.add(r)
        } else {
            ensureNode(segs).rows.add(r)
        }
    }

    fun build(node: FolderNode): EntryGroup {
        val children = node.children.keys.sorted().map { k -> build(node.children.getValue(k)) }
        val own = if (node.rows.isEmpty()) 0L else displayMonthNetCents(node.rows, reference)
        val net = own + children.sumOf { it.netCents }
        return EntryGroup(node.name, node.path, node.rows, children, net)
    }

    return rootChildren.keys.sorted().map { k -> build(rootChildren.getValue(k)) }
}

/** @deprecated Use groupEntriesByFolder. Kept for compatibility. */
fun groupEntriesByName(rows: List<Entry>, reference: YearMonth): List<EntryGroup> = groupEntriesByFolder(rows, reference)

/** Сумма строки за текущий месяц (доходы − расходы, в копейках; расходы отрицательные). */
fun entryNetCentsInMonth(r: Entry, reference: YearMonth): Long = monthFlow(listOf(r), reference, reference).netCents

/** Знак суммы строки для отображения: расход отрицательный, доход положительный. */
fun signedAmountCents(r: Entry): Long = if (r.kind == Kind.EXPENSE) -r.amountCents else r.amountCents

/** Строка завершена (старый период): задан endDate и он раньше начала reference-месяца. */
fun isCompletedRow(r: Entry, reference: YearMonth): Boolean {
    val end = r.endDate ?: return false
    return end.yearMonth < reference
}

/** Сумма «в этом месяце» для отображения в Детально: проценты — по помесячному расчёту (%/мес), обычные строки — вклад месяца. */
fun displayMonthNetCents(rows: List<Entry>, reference: YearMonth): Long {
    var inc = 0L
    var exp = 0L
    for (r in rows) {
        val c = if (r.hasPercent) monthlyInterestCents(r, reference, reference) else contributionCentsInMonth(r, reference, reference)
        if (r.kind == Kind.INCOME) inc += c else exp += c
    }
    return inc - exp
}

/**
 * Переместить строку [id] на [delta] (−1 = вверх, +1 = вниз) в порядке отображения.
 * При первом перемещении явный `order` проставляется всем строкам.
 */
fun moveEntry(rows: List<Entry>, id: String, delta: Int): List<Entry> {
    val sorted = sortedEntries(rows)
    val index = sorted.indexOfFirst { it.id == id }
    if (index < 0) return rows
    val target = index + delta
    if (target !in sorted.indices) return rows
    val materialized = sorted.mapIndexed { i, e -> e.copy(order = i) }.toMutableList()
    val tmp = materialized[index]
    materialized[index] = materialized[target]
    materialized[target] = tmp
    return materialized.mapIndexed { i, e -> e.copy(order = i) }
}

/** Тип строки. */
enum class Kind {
    INCOME,
    EXPENSE;

    /** +1 для дохода, -1 для расхода. */
    val sign: Long get() = if (this == INCOME) 1L else -1L
}

/** Периодичность строки. */
enum class Periodicity {
    /** Каждый месяц (сетка по месяцам; опц. дата начала). */
    MONTHLY,

    /** Разово, в указанную дату. */
    ONE_TIME
}

/** Плановые суммы или фактические (по конкретному месяцу). */
enum class AmountMode { PLANNED, ACTUAL }

/** Режим начисления процентов. Ставка всегда годовая. */
enum class AccrualMode {
    /** Помесячно: ставка/12 каждый месяц. */
    MONTHLY,

    /** Ежедневно: ставка/365 в день, суммируется по месяцам. */
    DAILY,

    /** В конце срока: вся накопленная сумма процентов одним платежом (нужна дата окончания; бессрочный → помесячно). */
    AT_END
}

/** Простая дата без зависимости от java.time / JS Date. Формат ISO: yyyy-MM-dd. */
data class SimpleDate(val year: Int, val month: Int, val day: Int) : Comparable<SimpleDate> {

    init {
        require(month in 1..12) { "month must be 1..12" }
        require(day in 1..daysInMonth(year, month)) { "day out of range: $this" }
    }

    val yearMonth: YearMonth get() = YearMonth(year, month)

    fun plusMonths(months: Int): SimpleDate {
        val total = (year * 12 + (month - 1)) + months
        val y = floorDiv(total, 12)
        val m = floorMod(total, 12) + 1
        val d = minOf(day, daysInMonth(y, m))
        return SimpleDate(y, m, d)
    }

    /** Дни с эпохи 1970-01-01 (UTC-стиль, без часовых поясов). */
    fun toEpochDay(): Long {
        // Алгоритм Howard Hinnant (public domain).
        var y = year.toLong()
        val m = month.toLong()
        val d = day.toLong()
        y -= if (m <= 2) 1 else 0
        val era = floorDiv(y, 400L)
        val yoe = y - era * 400L
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    override fun compareTo(other: SimpleDate): Int =
        compareValuesBy(this, other, { it.year }, { it.month }, { it.day })

    override fun toString(): String = "${pad4(year)}-${pad2(month)}-${pad2(day)}"

    companion object {
        fun parse(s: String): SimpleDate? {
            val t = s.trim()
            if (t.length != 10) return null
            val y = t.substring(0, 4).toIntOrNull() ?: return null
            if (t[4] != '-') return null
            val m = t.substring(5, 7).toIntOrNull() ?: return null
            if (t[7] != '-') return null
            val d = t.substring(8, 10).toIntOrNull() ?: return null
            if (m !in 1..12) return null
            if (d !in 1..daysInMonth(y, m)) return null
            return SimpleDate(y, m, d)
        }

        fun of(year: Int, month: Int, day: Int): SimpleDate? =
            if (month in 1..12 && day in 1..daysInMonth(year, month)) SimpleDate(year, month, day) else null

        /** Обратное к [toEpochDay]: дни с 1970-01-01 -> дата (алгоритм Howard Hinnant). */
        fun fromEpochDay(epochDay: Long): SimpleDate {
            val z = epochDay + 719468
            val era = floorDiv(z, 146097L)
            val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val y = yoe + era * 400
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val d = doy - (153 * mp + 2) / 5 + 1
            val m = if (mp < 10) mp + 3 else mp - 9
            return SimpleDate((if (m <= 2) y + 1 else y).toInt(), m.toInt(), d.toInt())
        }

        fun today(): SimpleDate = currentToday()
    }
}

/** Год + месяц (1..12). Сетка прогноза строится по месяцам. */
data class YearMonth(val year: Int, val month: Int) : Comparable<YearMonth> {
    init { require(month in 1..12) { "month must be 1..12" } }

    fun plusMonths(months: Int): YearMonth {
        val total = (year * 12 + (month - 1)) + months
        return YearMonth(floorDiv(total, 12), floorMod(total, 12) + 1)
    }

    fun daysInMonth(): Int = daysInMonth(year, month)

    override fun compareTo(other: YearMonth): Int = compareValuesBy(this, other, { it.year }, { it.month })

    override fun toString(): String = "${pad4(year)}-${pad2(month)}"

    companion object {
        fun parse(s: String): YearMonth? {
            val t = s.trim()
            if (t.length != 7) return null
            val y = t.substring(0, 4).toIntOrNull() ?: return null
            if (t[4] != '-') return null
            val m = t.substring(5, 7).toIntOrNull() ?: return null
            if (m !in 1..12) return null
            return YearMonth(y, m)
        }
    }
}

/**
 * Строка таблицы: доход или расход. Суммы — в копейках, знак задаётся [kind].
 *
 * @param startDate дата строки / начало периодичности / **начало начисления процентов** (единое поле).
 *   `MONTHLY`: опц. (иначе с текущего месяца); `ONE_TIME`: обязательно.
 * @param endDate **дата окончания** процентов/вклада. **null = бессрочный**, начисляем каждый месяц.
 *   (Раньше было «срок в месяцах»; миграция при чтении JSON/CSV.)
 */
data class Entry(
    val id: String,
    val kind: Kind,
    val name: String,
    /** Название папки (иерархия); null/пусто = группа «(без папки)». */
    val folder: String? = null,
    val amountCents: Long,
    val periodicity: Periodicity,
    val startDate: SimpleDate?,
    val hasPercent: Boolean,
    val annualRatePercent: Double,
    val accrualMode: AccrualMode,
    /** Дата окончания (необяз.); null = бессрочный + начислять каждый месяц. */
    val endDate: SimpleDate?,
    /** Режим суммы: планово (по умолчанию) или фактически. */
    val amountMode: AmountMode = AmountMode.PLANNED,
    /** Фактические суммы по месяцам: "YYYY-MM" -> копейки. Факт имеет приоритет над планом. */
    val actuals: Map<String, Long> = emptyMap(),
    /** Ручной порядок в таблице (0 = по умолчанию: доходы по алфавиту, затем расходы). */
    val order: Int = 0
) {
    val isDeposit: Boolean get() = kind == Kind.INCOME && hasPercent
    val isLoanPercent: Boolean get() = kind == Kind.EXPENSE && hasPercent
}

/** Итоги по таблице. Все поля — копейки. */
data class Totals(
    val incomeBaseCents: Long,
    val expenseBaseCents: Long,
    val baseTotalCents: Long,
    val incomeInterestCents: Long,
    val expenseInterestCents: Long,
    val totalCents: Long,
    /** Баланс (доходы−расходы) на начало текущего месяца. */
    val startBalanceCents: Long = 0L,
    /** Доходы текущего месяца (обычные + начисленные проценты в пересчёте на месяц). */
    val monthIncomeCents: Long = 0L,
    /** Расходы текущего месяца. */
    val monthExpenseCents: Long = 0L,
    /** Баланс на конец текущего месяца. */
    val endBalanceCents: Long = 0L
)

/** Движение денег за месяц. Копейки. */
data class MonthFlow(
    val month: YearMonth,
    val incomeCents: Long,
    val expenseCents: Long
) {
    val netCents: Long get() = incomeCents - expenseCents
}

// ---------------------------------------------------------------------------
// Даты
// ---------------------------------------------------------------------------

fun isLeapYear(year: Int): Boolean =
    (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

fun daysInMonth(year: Int, month: Int): Int = when (month) {
    1, 3, 5, 7, 8, 10, 12 -> 31
    4, 6, 9, 11 -> 30
    2 -> if (isLeapYear(year)) 29 else 28
    else -> 0
}

fun floorDiv(a: Int, b: Int): Int {
    val q = a / b
    return if ((a % b != 0) && ((a < 0) != (b < 0))) q - 1 else q
}

fun floorMod(a: Int, b: Int): Int = a - floorDiv(a, b) * b

fun floorDiv(a: Long, b: Long): Long {
    val q = a / b
    return if ((a % b != 0L) && ((a < 0L) != (b < 0L))) q - 1L else q
}

/** Количество месяцев от [start] до [end) (>=0). */
fun monthsBetween(start: YearMonth, end: YearMonth): Int {
    if (end <= start) return 0
    return (end.year - start.year) * 12 + (end.month - start.month)
}

internal expect fun currentToday(): SimpleDate

// ---------------------------------------------------------------------------
// Деньги
// ---------------------------------------------------------------------------

fun roundCents(x: Double): Long = round(x).toLong()

/** Форматирование копеек в строку "1 234,56 ₽". */
fun formatRub(cents: Long): String {
    if (cents == Long.MIN_VALUE) return "-92 233 720 368 547 758,08 ₽"
    val neg = cents < 0
    val abs = if (neg) -cents else cents
    val rubles = abs / 100
    val kop = abs % 100
    val rubStr = groupThousands(rubles)
    val kopStr = if (kop < 10) "0$kop" else kop.toString()
    return (if (neg) "-" else "") + rubStr + "," + kopStr + " ₽"
}

private fun groupThousands(n: Long): String {
    val s = n.toString()
    val sb = StringBuilder()
    var count = 0
    for (i in s.length - 1 downTo 0) {
        sb.append(s[i])
        count++
        if (count % 3 == 0 && i != 0) sb.append(' ')
    }
    return sb.reverse().toString()
}

/** Разбор суммы в рублях (строка, запятая или точка) -> копейки. null если некорректно. */
fun parseRubToCents(s: String): Long? {
    val t = s.trim().replace(" ", "").replace("₽", "").replace("руб", "", ignoreCase = true)
    if (t.isEmpty()) return null
    val normalized = t.replace(',', '.')
    if (normalized.count { it == '.' } > 1) return null
    val neg = normalized.startsWith("-")
    val body = if (neg || normalized.startsWith("+")) normalized.substring(1) else normalized
    if (body.isEmpty()) return null
    val parts = body.split('.')
    val intPart = parts[0].ifEmpty { "0" }
    if (intPart.any { !it.isDigit() }) return null
    val fracRaw = if (parts.size > 1) parts[1] else ""
    if (fracRaw.any { !it.isDigit() }) return null
    if (fracRaw.length > 2) return null
    val frac2 = (fracRaw + "00").substring(0, 2)
    val rubles = intPart.toLongOrNull() ?: return null
    val kop = frac2.toLongOrNull() ?: return null
    if (rubles > (Long.MAX_VALUE - kop) / 100L) return null
    var cents = rubles * 100 + kop
    if (neg) cents = -cents
    return cents
}

// ---------------------------------------------------------------------------
// Периодичность и график капитала
// ---------------------------------------------------------------------------

fun startMonthOf(row: Entry, reference: YearMonth): YearMonth = when (row.periodicity) {
    Periodicity.ONE_TIME -> row.startDate?.yearMonth ?: reference
    Periodicity.MONTHLY -> row.startDate?.yearMonth ?: reference
}

/** Месяц начала начисления процентов = месяц даты строки (единое поле). */
fun percentStartMonth(row: Entry, reference: YearMonth): YearMonth = startMonthOf(row, reference)

/** Месяц окончания (endDate); null = бессрочный. */
fun endMonth(row: Entry): YearMonth? = row.endDate?.yearMonth

/**
 * Эффективная сумма строки в месяц [m]: если для месяца указан факт — берётся факт,
 * иначе плановая сумма. (Режим amountMode сохранён для совместимости, но факт имеет приоритет.)
 */
fun effectiveAmountCents(row: Entry, m: YearMonth): Long {
    row.actuals[m.toString()]?.let { return it }
    return row.amountCents
}

/** Капитал, добавляемый этой строкой в месяц [m] (копейки, положительное; знак применяется отдельно). */
fun contributionCentsInMonth(row: Entry, m: YearMonth, reference: YearMonth): Long {
    val start = startMonthOf(row, reference)
    if (m < start) return 0L
    if (row.hasPercent) {
        // Тело вклада/кредита добавляется ОДИН раз в месяц начала, независимо от периодичности.
        // Иначе при «ежемесячно» база удваивалась и проценты считались с 2 000 000 вместо 1 000 000.
        val end = endMonth(row)
        if (end != null && m > end) return 0L
        return if (m == start) effectiveAmountCents(row, m) else 0L
    }
    val amount = effectiveAmountCents(row, m)
    return when (row.periodicity) {
        Periodicity.ONE_TIME -> if (m == start) amount else 0L
        Periodicity.MONTHLY -> amount
    }
}

/** Капитал (тело) этой строки, присутствующий в месяце [m] ДО начисления процентов. Положительное число. */
fun principalCentsInMonth(row: Entry, m: YearMonth, reference: YearMonth): Long {
    val start = startMonthOf(row, reference)
    if (m < start) return 0L
    if (row.hasPercent) {
        // Тело вклада/кредита добавляется один раз в месяц начала и не повторяется.
        val end = endMonth(row)
        if (end != null && start > end) return 0L
        return effectiveAmountCents(row, start)
    }
    return when (row.periodicity) {
        Periodicity.ONE_TIME -> effectiveAmountCents(row, start)
        Periodicity.MONTHLY -> {
            // Сумма за start..m: плановая * число месяцев + поправки по фактическим суммам.
            val count = monthsBetween(start, m) + 1L
            var total = row.amountCents * count
            if (row.actuals.isNotEmpty()) {
                for ((key, value) in row.actuals) {
                    val ym = YearMonth.parse(key) ?: continue
                    if (key == ym.toString() && ym >= start && ym <= m) {
                        total += value - row.amountCents
                    }
                }
            }
            total
        }
    }
}

// ---------------------------------------------------------------------------
// Начисление процентов (годовая ставка, простые проценты)
// ---------------------------------------------------------------------------

/**
 * Дни начисления в месяце [m] с учётом неполного первого/последнего месяца. null = полный месяц.
 * Интервал полуоткрытый [дата открытия, дата закрытия): день открытия не считается (26.11 -> 4),
 * день закрытия тоже (26.12 -> 25); закрытие 1-го числа -> 0; последний день месяца -> полный месяц.
 */
private fun partialDaysInMonth(row: Entry, m: YearMonth): Int? {
    val sd = row.startDate
    val ed = row.endDate
    val isStart = sd?.yearMonth == m
    val isEnd = ed?.yearMonth == m
    if (!isStart && !isEnd) return null
    return when {
        // isStart/isEnd гарантируют, что даты не null
        isStart && isEnd -> (ed!!.day - sd!!.day).coerceAtLeast(0)
        isStart -> if (sd!!.day <= 1) null else (m.daysInMonth() - sd.day).coerceAtLeast(0)
        isEnd -> if (ed!!.day >= m.daysInMonth()) null else (ed.day - 1).coerceAtLeast(0)
        else -> null
    }
}

/** Проценты за месяц с учётом неполных месяцев (дневная пропорция). */
private fun baseInterestCents(row: Entry, m: YearMonth, principal: Long): Long {
    val rate = row.annualRatePercent / 100.0
    val partial = partialDaysInMonth(row, m)
    return when {
        partial != null -> roundCents(principal * rate * partial.toDouble() / 365.0)
        row.accrualMode == AccrualMode.DAILY -> roundCents(principal * rate * m.daysInMonth().toDouble() / 365.0)
        else -> roundCents(principal * rate / 12.0)
    }
}

/** Начисленные проценты за КОНКРЕТНЫЙ месяц [m] (копейки, положительное; знак применяется отдельно). */
fun interestCentsInMonth(row: Entry, m: YearMonth, reference: YearMonth): Long {
    if (!row.hasPercent || row.amountCents <= 0L || row.annualRatePercent <= 0.0) return 0L
    val start = percentStartMonth(row, reference)
    if (m < start) return 0L
    val end = endMonth(row)
    if (end != null && m > end) return 0L          // месяц закрытия ВКЛЮЧЁН
    val principal = principalCentsInMonth(row, m, reference)

    if (end == null) return baseInterestCents(row, m, principal)   // бессрочный
    if (row.accrualMode == AccrualMode.AT_END) {
        if (m != end) return 0L
        return accruedSimpleInterest(row, start, end, reference)
    }
    return baseInterestCents(row, m, principal)
}

/**
 * «%/мес»: расчётная сумма, как если бы проценты начислялись помесячно, независимо от режима
 * (разово/ежедневно/помесячно). В месяце открытия или закрытия — по дням:
 * `годовая ставка × дни действия в месяце / дней в году`.
 */
fun monthlyInterestCents(row: Entry, m: YearMonth, reference: YearMonth): Long {
    if (!row.hasPercent || row.amountCents <= 0L || row.annualRatePercent <= 0.0) return 0L
    val start = percentStartMonth(row, reference)
    if (m < start) return 0L
    val end = endMonth(row)
    if (end != null && m > end) return 0L
    val principal = principalCentsInMonth(row, m, reference)
    val rate = row.annualRatePercent / 100.0
    val partial = partialDaysInMonth(row, m)
    return if (partial != null) roundCents(principal * rate * partial.toDouble() / 365.0)
    else roundCents(principal * rate / 12.0)
}

/** Проценты за весь срок `[start..end]` (включая неполный месяц закрытия), одним платежом. */
private fun accruedSimpleInterest(row: Entry, start: YearMonth, end: YearMonth, reference: YearMonth): Long {
    val rate = row.annualRatePercent / 100.0
    var total = 0L
    var cur = start
    var guard = 0
    while (cur <= end && guard < 100000) {
        val principal = principalCentsInMonth(row, cur, reference)
        val partial = partialDaysInMonth(row, cur)
        // округляем каждый месяц, как в колонке «%/мес», чтобы суммы совпадали
        total += when {
            partial != null -> roundCents(principal * rate * partial.toDouble() / 365.0)
            row.accrualMode == AccrualMode.DAILY -> roundCents(principal * rate * cur.daysInMonth().toDouble() / 365.0)
            else -> roundCents(principal * rate / 12.0)
        }
        cur = cur.plusMonths(1)
        guard++
    }
    return total
}

/** Сумма начисленных процентов (копейки, положительное). */
fun accruedInterestCents(row: Entry, reference: YearMonth): Long {
    if (!row.hasPercent || row.amountCents <= 0L || row.annualRatePercent <= 0.0) return 0L
    val start = percentStartMonth(row, reference)
    val end = endMonth(row)
    // конечный срок -> за весь срок; бессрочный -> уже начисленное на текущий момент (не бесконечность)
    val limit = end?.plusMonths(1) ?: reference
    if (limit <= start) return 0L
    var total = 0L
    var cur = start
    var guard = 0
    while (cur < limit && guard < 100000) {
        total += interestCentsInMonth(row, cur, reference)
        cur = cur.plusMonths(1)
        guard++
    }
    return total
}

// ---------------------------------------------------------------------------
// Помесячная сетка
// ---------------------------------------------------------------------------

/** Движение денег за конкретный месяц. */
fun monthFlow(rows: List<Entry>, m: YearMonth, reference: YearMonth): MonthFlow {
    var income = 0L
    var expense = 0L
    for (row in rows) {
        val sign = row.kind.sign
        if (row.hasPercent) {
            // процентная строка: в доход/расход идёт ТОЛЬКО начисленные проценты,
            // сама сумма (тело/вклад) не считается ни доходом, ни расходом
            val interest = interestCentsInMonth(row, m, reference)
            if (interest != 0L) { if (sign > 0) income += interest else expense += interest }
        } else {
            val cap = contributionCentsInMonth(row, m, reference)
            if (cap != 0L) { if (sign > 0) income += cap else expense += cap }
        }
    }
    return MonthFlow(m, income, expense)
}

fun netMonth(rows: List<Entry>, m: YearMonth, reference: YearMonth): Long = monthFlow(rows, m, reference).netCents

/**
 * Поток за месяц для ИТОГОВ: проценты берутся начисленные за месяц ([monthlyInterestCents]),
 * а не выплаченные (у `AT_END` выплата в конце срока). Тело вклада/кредита не входит.
 */
fun accrualMonthFlow(rows: List<Entry>, m: YearMonth, reference: YearMonth): MonthFlow {
    var income = 0L
    var expense = 0L
    for (row in rows) {
        val sign = row.kind.sign
        if (row.hasPercent) {
            // фактическое начисление месяца: для AT_END вся сумма выплачивается в месяце закрытия
            val interest = interestCentsInMonth(row, m, reference)
            if (interest != 0L) { if (sign > 0) income += interest else expense += interest }
        } else {
            val cap = contributionCentsInMonth(row, m, reference)
            if (cap != 0L) { if (sign > 0) income += cap else expense += cap }
        }
    }
    return MonthFlow(m, income, expense)
}

/**
 * Поток для БАЛАНСА: в отличие от [accrualMonthFlow], тело вклада/кредита ВХОДИТ в баланс
 * (доход +, расход −), но не в «Доходы/Расходы». Проценты — начисленные за месяц.
 */
fun balanceMonthFlow(rows: List<Entry>, m: YearMonth, reference: YearMonth): MonthFlow {
    var income = 0L
    var expense = 0L
    for (row in rows) {
        val sign = row.kind.sign
        val cap = contributionCentsInMonth(row, m, reference)   // для %-строки — тело один раз
        if (cap != 0L) { if (sign > 0) income += cap else expense += cap }
        // фактическое начисление: AT_END учитывается в месяце закрытия
        val interest = interestCentsInMonth(row, m, reference)
        if (interest != 0L) { if (sign > 0) income += interest else expense += interest }
    }
    return MonthFlow(m, income, expense)
}

/** Тело процентных строк, начавшихся ровно в месяце [m] (со знаком: доход +, расход −). */
fun percentPrincipalInMonth(rows: List<Entry>, m: YearMonth, reference: YearMonth): Long {
    var sum = 0L
    for (row in rows) {
        if (!row.hasPercent) continue
        val cap = contributionCentsInMonth(row, m, reference)
        if (cap != 0L) sum += row.kind.sign * cap
    }
    return sum
}

/** Самый ранний месяц, в котором есть данные (для накопительного баланса). */
fun firstMonth(rows: List<Entry>, reference: YearMonth): YearMonth? =
    rows.minOfOrNull { startMonthOf(it, reference) }

/**
 * Баланс на начало месяца [reference] ТОЛЬКО из прошлых месяцев (без тела, начавшегося в этом месяце).
 */
fun rawBalanceAtStartCents(rows: List<Entry>, reference: YearMonth): Long {
    val first = firstMonth(rows, reference) ?: return 0L
    if (first >= reference) return 0L
    var sum = 0L
    var cur = first
    var guard = 0
    while (cur < reference && guard < 100000) {
        sum += balanceMonthFlow(rows, cur, reference).netCents
        cur = cur.plusMonths(1)
        guard++
    }
    return sum
}

/**
 * «Сумма в начале»: баланс прошлых месяцев + тело вкладов/кредитов, начавшихся в этом месяце.
 * (Вклад, открытый в текущем месяце, входит в сумму в начале и затем в сумму в конце.)
 */
fun balanceAtStartCents(rows: List<Entry>, reference: YearMonth): Long =
    rawBalanceAtStartCents(rows, reference) + percentPrincipalInMonth(rows, reference, reference)

/** «Остаток» на конец месяца [m]: накопительный баланс (тела вкладов/кредитов + доходы − расходы). */
fun balanceAtEndCents(rows: List<Entry>, m: YearMonth, reference: YearMonth): Long =
    rawBalanceAtStartCents(rows, m) + balanceMonthFlow(rows, m, reference).netCents

/** Месяц сетки + остаток на его конец. */
data class MonthBalance(val flow: MonthFlow, val endBalanceCents: Long)

/** Сетка месяцев [from..to] с «Остатком» на конец каждого месяца. */
fun monthlyBalances(rows: List<Entry>, from: YearMonth, to: YearMonth, reference: YearMonth): List<MonthBalance> {
    val out = ArrayList<MonthBalance>()
    if (from > to) return out
    // Накопительный баланс считается один раз за проход, без повторного пересчёта с начала.
    var balance = 0L
    val first = firstMonth(rows, reference)
    if (first != null) {
        if (first < from) {
            var cur: YearMonth = first
            var guard = 0
            while (cur < from && guard < 100000) {
                balance += balanceMonthFlow(rows, cur, reference).netCents
                cur = cur.plusMonths(1)
                guard++
            }
        }
    }
    var cur = from
    var guard = 0
    while (cur <= to && guard < 100000) {
        val flow = monthFlow(rows, cur, reference)
        balance += balanceMonthFlow(rows, cur, reference).netCents
        out.add(MonthBalance(flow, balance))
        cur = cur.plusMonths(1)
        guard++
    }
    return out
}

/** Прогноз за месяц: чистый поток следующего календарного месяца относительно [reference]. */
fun forecastNextMonthCents(rows: List<Entry>, reference: YearMonth): Long = netMonth(rows, reference.plusMonths(1), reference)

/** Сетка месяцев [from..to] включительно. */
fun monthlySchedule(rows: List<Entry>, from: YearMonth, to: YearMonth, reference: YearMonth): List<MonthFlow> {
    val out = ArrayList<MonthFlow>()
    var cur = from
    var guard = 0
    while (cur <= to && guard < 100000) {
        out.add(monthFlow(rows, cur, reference))
        cur = cur.plusMonths(1)
        guard++
    }
    return out
}

// ---------------------------------------------------------------------------
// Итоги
// ---------------------------------------------------------------------------

fun totals(rows: List<Entry>, reference: YearMonth): Totals {
    var incomeBase = 0L
    var expenseBase = 0L
    var incomeInterest = 0L
    var expenseInterest = 0L
    for (row in rows) {
        if (row.hasPercent) {
            // сама сумма вклада/кредита не идёт в доход/расход; проценты — ПОМЕСЯЧНО (начисление)
            val interest = monthlyInterestCents(row, reference, reference)
            if (interest != 0L) { if (row.kind == Kind.INCOME) incomeInterest += interest else expenseInterest += interest }
        } else {
            // базовая сумма = эффективная (факт, если задан для месяца, иначе план)
            val amount = effectiveAmountCents(row, reference)
            if (row.kind == Kind.INCOME) incomeBase += amount else expenseBase += amount
        }
    }
    val baseTotal = incomeBase - expenseBase
    val total = baseTotal + incomeInterest - expenseInterest
    val start = balanceAtStartCents(rows, reference)
    val flow = accrualMonthFlow(rows, reference, reference)
    return Totals(
        incomeBaseCents = incomeBase,
        expenseBaseCents = expenseBase,
        baseTotalCents = baseTotal,
        incomeInterestCents = incomeInterest,
        expenseInterestCents = expenseInterest,
        totalCents = total,
        startBalanceCents = start,
        monthIncomeCents = flow.incomeCents,
        monthExpenseCents = flow.expenseCents,
        // строгое тождество: в конце = в начале + доходы − расходы
        endBalanceCents = start + flow.netCents
    )
}

// ---------------------------------------------------------------------------
// Валидация
// ---------------------------------------------------------------------------

fun validate(row: Entry): List<String> {
    val errors = ArrayList<String>()
    if (row.name.isBlank()) errors.add("name: не заполнено название")
    if (row.amountCents < 0L) errors.add("amount: сумма не может быть отрицательной")
    if (row.actuals.values.any { it < 0L }) errors.add("actuals: фактические суммы не могут быть отрицательными")
    if (row.periodicity == Periodicity.ONE_TIME && row.startDate == null) errors.add("startDate: для разовой строки нужна дата")
    if (row.hasPercent) {
        if (!row.annualRatePercent.isFinite()) {
            errors.add("annualRatePercent: ставка должна быть конечным числом")
        } else {
            if (row.annualRatePercent < 0.0) errors.add("annualRatePercent: годовые проценты не могут быть отрицательными")
            if (row.annualRatePercent > 10_000.0) errors.add("annualRatePercent: слишком большая ставка")
        }
        if (row.startDate == null && row.periodicity == Periodicity.ONE_TIME) errors.add("startDate: для процентов нужна дата начала")
        // дата окончания, если задана, не раньше даты начала
        if (row.endDate != null && row.startDate != null && row.endDate < row.startDate) {
            errors.add("endDate: дата окончания не может быть раньше даты начала")
        }
        // бессрочный допустим (endDate == null); тот же месяц допустим, если дата закрытия позже даты открытия
        if (row.endDate != null && row.startDate != null) {
            val startM = row.startDate.yearMonth
            val endM = row.endDate.yearMonth
            if (endM < startM) errors.add("endDate: дата окончания не может быть раньше даты начала")
            if (endM == startM && row.endDate.day <= row.startDate.day) {
                errors.add("endDate: дата окончания должна быть позже даты начала")
            }
        }
    }
    return errors
}

fun validateAll(rows: List<Entry>): Map<String, List<String>> {
    val out = LinkedHashMap<String, List<String>>()
    val counts = HashMap<String, Int>()
    for (row in rows) counts[row.id] = (counts[row.id] ?: 0) + 1
    for (row in rows) {
        val e = validate(row).toMutableList()
        if (row.id.isBlank()) e.add("id: не заполнен идентификатор")
        else if ((counts[row.id] ?: 0) > 1) e.add("id: дублируется идентификатор")
        if (e.isNotEmpty()) {
            val existing = out[row.id] ?: emptyList()
            out[row.id] = (existing + e).distinct()
        }
    }
    return out
}

/** Заменяет пустые и повторяющиеся идентификаторы новыми значениями, сохраняя порядок строк. */
fun normalizeIds(rows: List<Entry>, newId: () -> String): List<Entry> {
    val seen = HashSet<String>()
    return rows.map { row ->
        if (row.id.isNotBlank() && seen.add(row.id)) {
            row
        } else {
            var candidate = newId()
            var attempts = 0
            while (candidate.isBlank() || !seen.add(candidate)) {
                candidate = newId()
                if (++attempts > 1000) break
            }
            row.copy(id = candidate)
        }
    }
}

// ---------------------------------------------------------------------------
// Утилиты форматирования
// ---------------------------------------------------------------------------

internal fun pad2(n: Int): String = if (n < 10) "0$n" else n.toString()
internal fun pad4(n: Int): String {
    val s = if (n < 0) (-n).toString() else n.toString()
    val padded = s.padStart(4, '0')
    return if (n < 0) "-$padded" else padded
}

package moneystat.core

import kotlin.math.round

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

/** Режим начисления процентов. Ставка всегда годовая. */
enum class AccrualMode {
    /** Помесячно: ставка/12 каждый месяц. */
    MONTHLY,

    /** Ежедневно: ставка/365 в день, суммируется по месяцам. */
    DAILY,

    /** В конце срока: вся накопленная сумма процентов одним платежом. */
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
        val yoe = y - era * 400L                     // [0, 399]
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1  // [0, 365]
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy                   // [0, 146096]
        return era * 146097 + doe - 719468
    }

    override fun compareTo(other: SimpleDate): Int =
        compareValuesBy(this, other, { it.year }, { it.month }, { it.day })

    override fun toString(): String =
        "${pad4(year)}-${pad2(month)}-${pad2(day)}"

    companion object {
        fun parse(s: String): SimpleDate? {
            val t = s.trim()
            if (t.length < 10) return null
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

    override fun compareTo(other: YearMonth): Int =
        compareValuesBy(this, other, { it.year }, { it.month })

    override fun toString(): String = "${pad4(year)}-${pad2(month)}"

    companion object {
        fun parse(s: String): YearMonth? {
            val t = s.trim()
            if (t.length < 7) return null
            val y = t.substring(0, 4).toIntOrNull() ?: return null
            if (t[4] != '-') return null
            val m = t.substring(5, 7).toIntOrNull() ?: return null
            if (m !in 1..12) return null
            return YearMonth(y, m)
        }
    }
}

/** Строка таблицы: доход или расход. Суммы — в копейках (целое), знак задаётся [kind]. */
data class Entry(
    val id: String,
    val kind: Kind,
    val name: String,
    /** Сумма строки (>= 0), копейки. Для процентных строк — базовая сумма/тело. */
    val amountCents: Long,
    val periodicity: Periodicity,
    /** Ежемесячно: опц. дата начала (иначе считаем с текущего месяца). Разово: дата. */
    val startDate: SimpleDate?,
    /** «Вклад» (доход) / «Проценты» (расход). */
    val hasPercent: Boolean,
    /** Годовая ставка в процентах, например 12.5. */
    val annualRatePercent: Double,
    val accrualMode: AccrualMode,
    /** Срок в месяцах (>=1). Обязателен для процентных строк. */
    val termMonths: Int,
    /** Дата начала начисления процентов; по умолчанию = [startDate]. */
    val percentStartDate: SimpleDate?
) {
    val isDeposit: Boolean get() = kind == Kind.INCOME && hasPercent
    val isLoanPercent: Boolean get() = kind == Kind.EXPENSE && hasPercent
}

/** Итоги по таблице. Все поля — копейки. */
data class Totals(
    /** Σ доходы (суммы строк, по одному разу). */
    val incomeBaseCents: Long,
    /** Σ расходы (суммы строк, по одному разу). */
    val expenseBaseCents: Long,
    /** Σ доходы − Σ расходы (по сумме). */
    val baseTotalCents: Long,
    /** Начисленные проценты-доходы за весь срок (вклады). */
    val incomeInterestCents: Long,
    /** Начисленные проценты-расходы за весь срок (кредиты). */
    val expenseInterestCents: Long,
    /** Итого с процентами за весь срок. */
    val totalCents: Long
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

internal expect fun currentToday(): SimpleDate

// ---------------------------------------------------------------------------
// Деньги
// ---------------------------------------------------------------------------

fun roundCents(x: Double): Long = round(x).toLong()

/** Форматирование копеек в строку "1 234,56 ₽". */
fun formatRub(cents: Long): String {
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
    // ровно одна точка-разделитель дробной части
    if (normalized.count { it == '.' } > 1) return null
    val neg = normalized.startsWith("-")
    val body = if (neg || normalized.startsWith("+")) normalized.substring(1) else normalized
    if (body.isEmpty()) return null
    val parts = body.split('.')
    val intPart = parts[0].ifEmpty { "0" }
    if (intPart.any { !it.isDigit() }) return null
    val fracRaw = if (parts.size > 1) parts[1] else ""
    if (fracRaw.any { !it.isDigit() }) return null
    val frac2 = (fracRaw + "00").substring(0, 2)
    val rubles = intPart.toLongOrNull() ?: return null
    val kop = frac2.toLongOrNull() ?: return null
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

fun percentStartMonth(row: Entry, reference: YearMonth): YearMonth {
    val d = row.percentStartDate ?: row.startDate
    return d?.yearMonth ?: reference
}

/** Капитал, добавляемый этой строкой в месяц [m] (копейки, положительное число; знак применяется отдельно). */
fun contributionCentsInMonth(row: Entry, m: YearMonth, reference: YearMonth): Long {
    val start = startMonthOf(row, reference)
    if (m < start) return 0L
    // для процентных строк взносы прекращаются по истечении срока
    if (row.hasPercent) {
        val pStart = percentStartMonth(row, reference)
        if (m >= pStart.plusMonths(row.termMonths)) return 0L
    }
    return when (row.periodicity) {
        Periodicity.ONE_TIME -> if (m == start) row.amountCents else 0L
        Periodicity.MONTHLY -> row.amountCents
    }
}

/** Капитал (тело) этой строки, присутствующий в месяце [m] ДО начисления процентов. Положительное число. */
fun principalCentsInMonth(row: Entry, m: YearMonth, reference: YearMonth): Long {
    // суммируем все взносы с начала и до месяца m включительно (простая модель без погашения тела)
    var principal = 0L
    var cur = startMonthOf(row, reference)
    var guard = 0
    while (cur <= m && guard < 100000) {
        principal += contributionCentsInMonth(row, cur, reference)
        cur = cur.plusMonths(1)
        guard++
    }
    return principal
}

// ---------------------------------------------------------------------------
// Начисление процентов (годовая ставка, простые проценты)
// ---------------------------------------------------------------------------

/**
 * Начисленные проценты по строке, разложенные по месяцам.
 * Ключ — месяц поступления/списания процентов; значение — копейки (положительное; знак применяется отдельно).
 */
fun interestByMonthCents(row: Entry, reference: YearMonth): Map<YearMonth, Long> {
    if (!row.hasPercent || row.amountCents <= 0L || row.annualRatePercent <= 0.0 || row.termMonths <= 0) {
        return emptyMap()
    }
    val rate = row.annualRatePercent / 100.0
    val start = percentStartMonth(row, reference)
    val term = row.termMonths
    val result = HashMap<YearMonth, Long>()

    var principal = 0L
    var accruedForAtEnd = 0.0

    for (i in 0 until term) {
        val m = start.plusMonths(i)
        principal += contributionCentsInMonth(row, m, reference)

        val monthlyRate = rate / 12.0
        val interestMonth: Double = when (row.accrualMode) {
            AccrualMode.MONTHLY -> principal * monthlyRate
            AccrualMode.DAILY -> principal * rate * m.daysInMonth().toDouble() / 365.0
            AccrualMode.AT_END -> principal * monthlyRate
        }

        when (row.accrualMode) {
            AccrualMode.AT_END -> accruedForAtEnd += interestMonth
            AccrualMode.MONTHLY, AccrualMode.DAILY -> {
                val v = roundCents(interestMonth)
                if (v != 0L) result[m] = (result[m] ?: 0L) + v
            }
        }
    }

    if (row.accrualMode == AccrualMode.AT_END) {
        val v = roundCents(accruedForAtEnd)
        val endMonth = start.plusMonths(term)            // выплата по окончании срока
        if (v != 0L) result[endMonth] = (result[endMonth] ?: 0L) + v
    }

    return result
}

/** Сумма начисленных процентов за весь срок (копейки, положительное число). */
fun accruedInterestCents(row: Entry, reference: YearMonth): Long =
    interestByMonthCents(row, reference).values.fold(0L) { acc, v -> acc + v }

// ---------------------------------------------------------------------------
// Помесячная сетка
// ---------------------------------------------------------------------------

/** Движение денег за конкретный месяц. */
fun monthFlow(rows: List<Entry>, m: YearMonth, reference: YearMonth): MonthFlow {
    var income = 0L
    var expense = 0L
    for (row in rows) {
        val sign = row.kind.sign
        // капитал
        val cap = contributionCentsInMonth(row, m, reference)
        if (cap != 0L) {
            if (sign > 0) income += cap else expense += cap
        }
        // проценты
        val interest = interestByMonthCents(row, reference)[m] ?: 0L
        if (interest != 0L) {
            if (sign > 0) income += interest else expense += interest
        }
    }
    return MonthFlow(m, income, expense)
}

/** Чистый поток за месяц (копейки). */
fun netMonth(rows: List<Entry>, m: YearMonth, reference: YearMonth): Long =
    monthFlow(rows, m, reference).netCents

/** Прогноз за месяц: чистый поток следующего календарного месяца относительно [reference]. */
fun forecastNextMonthCents(rows: List<Entry>, reference: YearMonth): Long =
    netMonth(rows, reference.plusMonths(1), reference)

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
        if (row.kind == Kind.INCOME) incomeBase += row.amountCents else expenseBase += row.amountCents
        val interest = accruedInterestCents(row, reference)
        if (interest != 0L) {
            if (row.kind == Kind.INCOME) incomeInterest += interest else expenseInterest += interest
        }
    }

    val baseTotal = incomeBase - expenseBase
    val total = baseTotal + incomeInterest - expenseInterest
    return Totals(
        incomeBaseCents = incomeBase,
        expenseBaseCents = expenseBase,
        baseTotalCents = baseTotal,
        incomeInterestCents = incomeInterest,
        expenseInterestCents = expenseInterest,
        totalCents = total
    )
}

// ---------------------------------------------------------------------------
// Валидация
// ---------------------------------------------------------------------------

fun validate(row: Entry): List<String> {
    val errors = ArrayList<String>()
    if (row.name.isBlank()) errors.add("name: не заполнено название")
    if (row.amountCents < 0L) errors.add("amount: сумма не может быть отрицательной")
    if (row.periodicity == Periodicity.ONE_TIME && row.startDate == null) {
        errors.add("startDate: для разовой строки нужна дата")
    }
    if (row.hasPercent) {
        if (row.annualRatePercent < 0.0) errors.add("annualRatePercent: годовые проценты не могут быть отрицательными")
        if (row.termMonths < 1) errors.add("termMonths: срок (мес.) должен быть >= 1 для процентной строки")
        if ((row.percentStartDate ?: row.startDate) == null && row.periodicity == Periodicity.ONE_TIME) {
            errors.add("percentStartDate/startDate: для процентов нужна дата начала")
        }
    }
    return errors
}

fun validateAll(rows: List<Entry>): Map<String, List<String>> {
    val out = LinkedHashMap<String, List<String>>()
    for (row in rows) {
        val e = validate(row)
        if (e.isNotEmpty()) out[row.id] = e
    }
    return out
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

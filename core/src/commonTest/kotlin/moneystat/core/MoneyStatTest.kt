package moneystat.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoneyStatTest {

    private val ref = YearMonth(2026, 12) // декабрь 2026

    private fun income(
        id: String = "i1",
        name: String = "Зарплата",
        amountCents: Long = 100_000,
        periodicity: Periodicity = Periodicity.MONTHLY,
        startDate: SimpleDate? = null
    ) = Entry(
        id = id, kind = Kind.INCOME, name = name, amountCents = amountCents,
        periodicity = periodicity, startDate = startDate,
        hasPercent = false, annualRatePercent = 0.0, accrualMode = AccrualMode.MONTHLY,
        termMonths = 0, percentStartDate = null
    )

    private fun expense(
        id: String = "e1",
        name: String = "Аренда",
        amountCents: Long = 50_000,
        periodicity: Periodicity = Periodicity.MONTHLY,
        startDate: SimpleDate? = null
    ) = Entry(
        id = id, kind = Kind.EXPENSE, name = name, amountCents = amountCents,
        periodicity = periodicity, startDate = startDate,
        hasPercent = false, annualRatePercent = 0.0, accrualMode = AccrualMode.MONTHLY,
        termMonths = 0, percentStartDate = null
    )

    // -------------------- Основной путь --------------------

    @Test
    fun monthlyIncomeAndExpense_baseTotalAndForecast() {
        val rows = listOf(
            income(amountCents = 100_000),          // +1000.00
            expense(amountCents = 50_000)            // -500.00
        )
        val t = totals(rows, ref)
        assertEquals(100_000, t.incomeBaseCents)
        assertEquals(50_000, t.expenseBaseCents)
        assertEquals(50_000, t.baseTotalCents)
        assertEquals(50_000, t.totalCents)           // без процентов total == base
        // прогноз на следующий месяц: ежемесячные строки повторяются
        assertEquals(50_000, forecastNextMonthCents(rows, ref))
        // текущий месяц
        assertEquals(50_000, netMonth(rows, ref, ref))
    }

    @Test
    fun oneTimeCountsOnlyInItsMonth() {
        val rows = listOf(
            income(amountCents = 100_000, periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 12, 15))
        )
        assertEquals(100_000, netMonth(rows, YearMonth(2026, 12), ref))
        assertEquals(0, netMonth(rows, YearMonth(2027, 1), ref))
        // прогноз на следующий месяц (2027-01) — ноль
        assertEquals(0, forecastNextMonthCents(rows, ref))
        // итого по сумме всё равно учитывает строку один раз
        assertEquals(100_000, totals(rows, ref).totalCents)
    }

    @Test
    fun monthlyStartDate_anchors() {
        val rows = listOf(income(amountCents = 10_000, startDate = SimpleDate(2027, 1, 1)))
        assertEquals(0, netMonth(rows, YearMonth(2026, 12), ref))   // до старта
        assertEquals(10_000, netMonth(rows, YearMonth(2027, 1), ref))
    }

    // -------------------- Вклад (доход + проценты) --------------------

    @Test
    fun deposit_monthlyAccrual_annualRate() {
        // Разовый вклад 1200.00, 12% годовых, срок 12 мес, помесячно.
        val dep = Entry(
            id = "d", kind = Kind.INCOME, name = "Вклад", amountCents = 120_000,
            periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 1, 1),
            hasPercent = true, annualRatePercent = 12.0, accrualMode = AccrualMode.MONTHLY,
            termMonths = 12, percentStartDate = null
        )
        val interest = accruedInterestCents(dep, ref)
        // 120000 * 0.12/12 = 1200 копеек в месяц * 12 = 14400 копеек
        assertEquals(14_400, interest)
        val t = totals(listOf(dep), ref)
        assertEquals(120_000, t.incomeBaseCents)
        assertEquals(14_400, t.incomeInterestCents)
        assertEquals(134_400, t.totalCents)
    }

    @Test
    fun deposit_atEnd_accrual_paidOnceAtEnd() {
        val dep = Entry(
            id = "d", kind = Kind.INCOME, name = "Вклад", amountCents = 100_000,
            periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 1, 1),
            hasPercent = true, annualRatePercent = 12.0, accrualMode = AccrualMode.AT_END,
            termMonths = 12, percentStartDate = null
        )
        val byMonth = interestByMonthCents(dep, ref)
        // один платёж в конце срока
        assertEquals(1, byMonth.size)
        assertEquals(12_000, byMonth[YearMonth(2027, 1)])   // 100000 * 0.12 = 12000 копеек
        assertEquals(12_000, accruedInterestCents(dep, ref))
    }

    @Test
    fun deposit_dailyAccrual_totalCloseToSimpleInterest() {
        val dep = Entry(
            id = "d", kind = Kind.INCOME, name = "Вклад", amountCents = 100_000,
            periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 1, 1),
            hasPercent = true, annualRatePercent = 12.0, accrualMode = AccrualMode.DAILY,
            termMonths = 12, percentStartDate = null
        )
        val interest = accruedInterestCents(dep, ref)
        // 100000 * 0.12 * daysInYear / 365 ; 2026 не високосный => 365 дней => ~12000 копеек
        // допускаем округление по месяцам
        assertTrue(interest in 11_900..12_100, "daily interest=$interest")
    }

    // -------------------- Кредит/расход + проценты --------------------

    @Test
    fun loanPercent_interestAddsToExpense() {
        // Разовый кредит 100000.00, 12% годовых, срок 12, помесячно; тело не погашается.
        val loan = Entry(
            id = "l", kind = Kind.EXPENSE, name = "Кредит", amountCents = 100_000_00,
            periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 1, 1),
            hasPercent = true, annualRatePercent = 12.0, accrualMode = AccrualMode.MONTHLY,
            termMonths = 12, percentStartDate = null
        )
        // 10000000 * 0.12/12 = 100000 копеек в месяц * 12 = 1_200_000 копеек
        assertEquals(1_200_000, accruedInterestCents(loan, ref))
        val t = totals(listOf(loan), ref)
        assertEquals(1_200_000, t.expenseInterestCents)
        assertEquals(-(100_000_00 + 1_200_000), t.totalCents)
    }

    // -------------------- Граничные случаи --------------------

    @Test
    fun leapYearFebruary_days() {
        assertEquals(29, daysInMonth(2024, 2))
        assertEquals(28, daysInMonth(2026, 2))
        assertTrue(isLeapYear(2024))
        assertTrue(!isLeapYear(2026))
        assertTrue(!isLeapYear(1900))
        assertTrue(isLeapYear(2000))
        // дата 31 января + 1 месяц -> 28/29 февраля, не падаем
        assertEquals(SimpleDate(2024, 2, 29), SimpleDate(2024, 1, 31).plusMonths(1))
        assertEquals(SimpleDate(2026, 2, 28), SimpleDate(2026, 1, 31).plusMonths(1))
    }

    @Test
    fun epochDay_knownValues() {
        assertEquals(0L, SimpleDate(1970, 1, 1).toEpochDay())
        assertEquals(1L, SimpleDate(1970, 1, 2).toEpochDay())
        assertEquals(-1L, SimpleDate(1969, 12, 31).toEpochDay())
    }

    @Test
    fun termOneMonth_singleAccrual() {
        val dep = Entry(
            id = "d", kind = Kind.INCOME, name = "Вклад", amountCents = 100_000,
            periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 1, 1),
            hasPercent = true, annualRatePercent = 12.0, accrualMode = AccrualMode.MONTHLY,
            termMonths = 1, percentStartDate = null
        )
        assertEquals(1_000, accruedInterestCents(dep, ref))   // 100000*0.12/12 = 1000 копеек
    }

    @Test
    fun zeroRate_noInterest() {
        val dep = Entry(
            id = "d", kind = Kind.INCOME, name = "Вклад", amountCents = 100_000,
            periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 1, 1),
            hasPercent = true, annualRatePercent = 0.0, accrualMode = AccrualMode.MONTHLY,
            termMonths = 12, percentStartDate = null
        )
        assertEquals(0, accruedInterestCents(dep, ref))
        assertTrue(interestByMonthCents(dep, ref).isEmpty())
    }

    @Test
    fun emptyTable_zeroTotals() {
        val t = totals(emptyList(), ref)
        assertEquals(0, t.totalCents)
        assertEquals(0, forecastNextMonthCents(emptyList(), ref))
    }

    @Test
    fun monthlySchedule_range() {
        val rows = listOf(income(amountCents = 10_000))
        val sched = monthlySchedule(rows, YearMonth(2026, 12), YearMonth(2027, 2), ref)
        assertEquals(3, sched.size)
        assertTrue(sched.all { it.incomeCents == 10_000L })
        assertEquals(YearMonth(2027, 2), sched.last().month)
    }

    // -------------------- Ошибочные сценарии --------------------

    @Test
    fun validation_flagsProblems() {
        val bad = Entry(
            id = "x", kind = Kind.INCOME, name = "  ", amountCents = -5,
            periodicity = Periodicity.ONE_TIME, startDate = null,
            hasPercent = true, annualRatePercent = -1.0, accrualMode = AccrualMode.MONTHLY,
            termMonths = 0, percentStartDate = null
        )
        val errs = validate(bad)
        assertTrue(errs.isNotEmpty())
        assertTrue(errs.any { it.startsWith("name") })
        assertTrue(errs.any { it.startsWith("amount") })
        assertTrue(errs.any { it.startsWith("startDate") })
        assertTrue(errs.any { it.startsWith("annualRatePercent") })
        assertTrue(errs.any { it.startsWith("termMonths") })
        assertTrue(validateAll(listOf(bad)).containsKey("x"))
        // корректная строка без ошибок
        assertTrue(validate(income()).isEmpty())
    }

    @Test
    fun parseRub_rejectsGarbage() {
        assertEquals(123_456, parseRubToCents("1234,56"))
        assertEquals(123_456, parseRubToCents("1234.56"))
        assertEquals(123_400, parseRubToCents("1234"))
        assertEquals(-100, parseRubToCents("-1,00"))
        assertEquals(100, parseRubToCents("+1,00"))
        assertNull(parseRubToCents(""))
        assertNull(parseRubToCents("abc"))
        assertNull(parseRubToCents("1,2,3"))
        assertNull(parseRubToCents("1.2.3"))
    }

    @Test
    fun json_roundTrip() {
        val rows = listOf(
            income(id = "a", name = "Зарплата \"в кавычках\"", amountCents = 123_456, startDate = SimpleDate(2026, 1, 1)),
            Entry(
                id = "b", kind = Kind.EXPENSE, name = "Ипотека\n2 строка", amountCents = 100_000_00,
                periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 3, 10),
                hasPercent = true, annualRatePercent = 9.5, accrualMode = AccrualMode.DAILY,
                termMonths = 240, percentStartDate = SimpleDate(2026, 3, 10)
            )
        )
        val json = entriesToJson(rows)
        val back = entriesFromJson(json)
        assertEquals(rows, back)
    }

    @Test
    fun json_brokenInput_returnsEmpty() {
        assertTrue(entriesFromJson("not json at all").isEmpty())
        assertTrue(entriesFromJson("{").isEmpty())
        assertTrue(entriesFromJson("[{\"id\":}]").isEmpty())
        assertTrue(entriesFromJson("").isEmpty())
    }

    @Test
    fun csv_roundTrip_andHeader() {
        val rows = listOf(
            income(id = "a", name = "Имя, с запятой", amountCents = 100, startDate = SimpleDate(2026, 1, 1)),
            expense(id = "b", name = "Кавычки \"тут\"", amountCents = 250)
        )
        val csv = entriesToCsv(rows)
        assertTrue(csv.startsWith(CSV_HEADER.joinToString(",")))
        val back = entriesFromCsv(csv) { i -> "gen$i" }
        assertEquals(rows.size, back.size)
        assertEquals(rows[0].name, back[0].name)
        assertEquals(rows[1].name, back[1].name)
        assertEquals(rows[0].amountCents, back[0].amountCents)
    }

    @Test
    fun formatRub_basic() {
        assertEquals("1 234,56 ₽", formatRub(123_456))
        assertEquals("-1 234,56 ₽", formatRub(-123_456))
        assertEquals("0,00 ₽", formatRub(0))
        assertEquals("100,00 ₽", formatRub(10_000))
    }

    @Test
    fun floorDivMod_negative() {
        assertEquals(-1, floorDiv(-1, 12))
        assertEquals(11, floorMod(-1, 12))
        assertEquals(YearMonth(2026, 12), YearMonth(2027, 1).plusMonths(-1))
    }
}

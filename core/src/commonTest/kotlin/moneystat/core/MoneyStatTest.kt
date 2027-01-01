package moneystat.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoneyStatTest {

    private val ref = YearMonth(2026, 12)

    private fun income(
        id: String = "i1",
        name: String = "Зарплата",
        amountCents: Long = 100_000,
        periodicity: Periodicity = Periodicity.MONTHLY,
        startDate: SimpleDate? = null
    ) = Entry(
        id = id, kind = Kind.INCOME, name = name, amountCents = amountCents,
        periodicity = periodicity, startDate = startDate,
        hasPercent = false, annualRatePercent = 0.0, accrualMode = AccrualMode.MONTHLY, endDate = null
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
        hasPercent = false, annualRatePercent = 0.0, accrualMode = AccrualMode.MONTHLY, endDate = null
    )

    private fun percent(
        id: String,
        kind: Kind,
        name: String,
        amountCents: Long,
        rate: Double,
        accrual: AccrualMode,
        startDate: SimpleDate,
        endDate: SimpleDate?,
        periodicity: Periodicity = Periodicity.ONE_TIME
    ) = Entry(
        id = id, kind = kind, name = name, amountCents = amountCents,
        periodicity = periodicity, startDate = startDate,
        hasPercent = true, annualRatePercent = rate, accrualMode = accrual, endDate = endDate
    )

    // -------------------- Основной путь --------------------

    @Test
    fun monthlyIncomeAndExpense_baseTotalAndForecast() {
        val rows = listOf(income(amountCents = 100_000), expense(amountCents = 50_000))
        val t = totals(rows, ref)
        assertEquals(100_000, t.incomeBaseCents)
        assertEquals(50_000, t.expenseBaseCents)
        assertEquals(50_000, t.baseTotalCents)
        assertEquals(50_000, t.totalCents)
        assertEquals(50_000, forecastNextMonthCents(rows, ref))
        assertEquals(50_000, netMonth(rows, ref, ref))
    }

    @Test
    fun oneTimeCountsOnlyInItsMonth() {
        val rows = listOf(income(amountCents = 100_000, periodicity = Periodicity.ONE_TIME, startDate = SimpleDate(2026, 12, 15)))
        assertEquals(100_000, netMonth(rows, YearMonth(2026, 12), ref))
        assertEquals(0, netMonth(rows, YearMonth(2027, 1), ref))
        assertEquals(0, forecastNextMonthCents(rows, ref))
        assertEquals(100_000, totals(rows, ref).totalCents)
    }

    @Test
    fun totals_reflectActualsForCurrentMonth() {
        val salary = income(amountCents = 5_000_000, startDate = SimpleDate(2026, 12, 1)).copy(actuals = mapOf("2026-12" to 4_200_000L))
        val t = totals(listOf(salary), ref)
        assertEquals(4_200_000, t.incomeBaseCents)
        assertEquals(4_200_000, t.monthIncomeCents)
        // строгое тождество: конец = начало + доходы − расходы
        assertEquals(t.startBalanceCents + t.monthIncomeCents - t.monthExpenseCents, t.endBalanceCents)
    }

    @Test
    fun monthlyStartDate_anchors() {
        val rows = listOf(income(amountCents = 10_000, startDate = SimpleDate(2027, 1, 1)))
        assertEquals(0, netMonth(rows, YearMonth(2026, 12), ref))
        assertEquals(10_000, netMonth(rows, YearMonth(2027, 1), ref))
    }

    // -------------------- Вклад --------------------

    @Test
    fun deposit_monthlyAccrual_annualRate() {
        val dep = percent("d", Kind.INCOME, "Вклад", 120_000, 12.0, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), SimpleDate(2027, 1, 1))
        assertEquals(14_400, accruedInterestCents(dep, ref))          // за весь срок
        val t = totals(listOf(dep), ref)
        // сумма вклада НЕ идёт в доход; проценты — помесячно (120000*0.12/12 = 1200)
        assertEquals(0, t.incomeBaseCents)
        assertEquals(1_200, t.incomeInterestCents)
        assertEquals(1_200, t.totalCents)
    }

    @Test
    fun percentPrincipalExcludedFromBaseAndFlow_onlyInterest() {
        // Вклад 1000.00 под 13% годовых
        val dep = percent("d", Kind.INCOME, "Вклад", 100_000, 13.0, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), null)
        val t = totals(listOf(dep), ref)
        assertEquals(0, t.incomeBaseCents)                       // 1000 сама не доход
        assertEquals(1_083, t.incomeInterestCents)               // 1000*0,13/12 = 10,8333 -> 1083 коп.
        assertEquals(1_083, t.totalCents)
        val flow = monthFlow(listOf(dep), ref, ref)
        assertEquals(1_083, flow.incomeCents)                   // в поток только проценты
    }

    @Test
    fun actualsOverridePlanForMonth() {
        val base = income(amountCents = 10_000, id = "s")
        val actual = base.copy(actuals = mapOf("2026-12" to 60_000L))
        assertEquals(60_000, effectiveAmountCents(actual, YearMonth(2026, 12)))
        assertEquals(10_000, effectiveAmountCents(actual, YearMonth(2027, 1)))   // нет факта -> план
        assertEquals(60_000, netMonth(listOf(actual), YearMonth(2026, 12), ref))
        assertEquals(10_000, netMonth(listOf(actual), YearMonth(2027, 1), ref))
        // факт имеет приоритет даже если режим сохранён как PLANNED (совместимость/ожидание пользователя)
        val plannedWithFact = actual.copy(amountMode = AmountMode.PLANNED)
        assertEquals(60_000, netMonth(listOf(plannedWithFact), YearMonth(2026, 12), ref))
    }

    @Test
    fun actualOverridesPlan_reportedOneTimeExpense() {
        // разовый расход 3300 в дек 2026, факт за 2026-12 = 1472 -> в расходах должен быть факт
        val row = Entry(
            id = "x", kind = Kind.EXPENSE, name = "Моя Яндекс СПЛИТ",
            amountCents = 330_000, periodicity = Periodicity.ONE_TIME,
            startDate = SimpleDate(2026, 12, 8), hasPercent = false,
            annualRatePercent = 0.0, accrualMode = AccrualMode.MONTHLY, endDate = null,
            amountMode = AmountMode.PLANNED, actuals = mapOf("2026-12" to 147_200L)
        )
        val flow = monthFlow(listOf(row), ref, ref)
        assertEquals(147_200, flow.expenseCents)
        assertEquals(0, flow.incomeCents)
        // без факта в другом месяце — план (но разовая только в своём месяце)
        assertEquals(0, monthFlow(listOf(row), YearMonth(2027, 1), ref).expenseCents)
    }

    @Test
    fun actualOverridesPlan_monthlyIncome() {
        val salary = income(amountCents = 5_000_000, startDate = SimpleDate(2026, 12, 1)).copy(
            actuals = mapOf("2026-12" to 4_200_000L)
        )
        assertEquals(4_200_000, monthFlow(listOf(salary), ref, ref).incomeCents)
        assertEquals(5_000_000, monthFlow(listOf(salary), YearMonth(2027, 1), ref).incomeCents)
    }

    @Test
    fun groupEntriesByFolder_groupsByFolder_andSumByCurrentMonth() {
        val rows = listOf(
            income(id = "a", name = "Зарплата", amountCents = 100_00).copy(folder = "Доходы"),
            income(id = "b", name = "Бонус", amountCents = 50_00).copy(folder = "Доходы"),
            expense(id = "c", name = "Аренда", amountCents = 30_00).copy(folder = "Расходы"),
            expense(id = "d", name = "Люба", amountCents = 10_00).copy(folder = "Семья"),
            expense(id = "e", name = "Мама", amountCents = 5_00).copy(folder = "Семья"),
            income(id = "f", name = "Без папки", amountCents = 1_00)
        )
        val groups = groupEntriesByFolder(rows, YearMonth(2026, 1))
        assertEquals(listOf("(без папки)", "Доходы", "Расходы", "Семья"), groups.map { it.name })
        val incomeGroup = groups.first { it.name == "Доходы" }
        assertEquals(150_00, incomeGroup.netCents)
        assertEquals(listOf("Бонус", "Зарплата"), incomeGroup.rows.map { it.name })
        val rent = groups.first { it.name == "Расходы" }
        assertEquals(-30_00, rent.netCents)
        val none = groups.first { it.name == "(без папки)" }
        assertEquals(1_00, none.netCents)
    }

    @Test
    fun groupEntriesByFolder_nestedPaths_buildsTree() {
        val rows = listOf(
            income(id = "a", name = "Вклад1", amountCents = 100_00).copy(folder = "Доходы/Вера"),
            income(id = "b", name = "Вклад2", amountCents = 50_00).copy(folder = "Доходы/Вера"),
            income(id = "c", name = "Зарплата", amountCents = 200_00).copy(folder = "Доходы")
        )
        val groups = groupEntriesByFolder(rows, YearMonth(2026, 1))
        assertEquals(listOf("Доходы"), groups.map { it.name })
        val income = groups.first()
        assertEquals(350_00, income.netCents) // includes children
        assertEquals(listOf("Зарплата"), income.rows.map { it.name })
        assertEquals(listOf("Вера"), income.children.map { it.name })
        val vera = income.children.first()
        assertEquals("Доходы/Вера", vera.path)
        assertEquals(150_00, vera.netCents)
        assertEquals(listOf("Вклад1", "Вклад2"), vera.rows.map { it.name })
    }

    @Test
    fun signedAmountCents_expenseNegative_incomePositive() {
        val inc = income(id = "a", name = "Зарплата", amountCents = 100_00)
        val exp = expense(id = "b", name = "Аренда", amountCents = 30_00)
        assertEquals(100_00, signedAmountCents(inc))
        assertEquals(-30_00, signedAmountCents(exp))
    }

    @Test
    fun fromEpochDay_roundTrip() {
        for (d in listOf(SimpleDate(1970, 1, 1), SimpleDate(2024, 2, 29), SimpleDate(2000, 12, 31), SimpleDate(1999, 1, 1))) {
            assertEquals(d, SimpleDate.fromEpochDay(d.toEpochDay()))
        }
    }

    @Test
    fun deposit_atEnd_accrual_paidOnceAtEnd() {
        val dep = percent("d", Kind.INCOME, "Вклад", 100_000, 12.0, AccrualMode.AT_END, SimpleDate(2026, 1, 1), SimpleDate(2027, 1, 1))
        assertEquals(12_000, interestCentsInMonth(dep, YearMonth(2027, 1), ref))
        assertEquals(0, interestCentsInMonth(dep, YearMonth(2026, 12), ref))
        assertEquals(12_000, accruedInterestCents(dep, ref))
    }

    @Test
    fun deposit_dailyAccrual_totalCloseToSimpleInterest() {
        val dep = percent("d", Kind.INCOME, "Вклад", 100_000, 12.0, AccrualMode.DAILY, SimpleDate(2026, 1, 1), SimpleDate(2027, 1, 1))
        val interest = accruedInterestCents(dep, ref)
        assertTrue(interest in 11_900..12_100, "daily interest=$interest")
    }

    /** Бессрочный вклад (endDate == null): начисляем каждый месяц; «в конце срока» -> помесячно; итог не бесконечен. */
    @Test
    fun indefiniteDeposit_accruesEveryMonth_notInfinite() {
        val dep = percent("d", Kind.INCOME, "Вклад", 120_000, 12.0, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), endDate = null)
        // начисляется в будущих месяцах тоже
        assertEquals(1_200, interestCentsInMonth(dep, YearMonth(2027, 1), ref))
        assertEquals(1_200, interestCentsInMonth(dep, YearMonth(2029, 6), ref))
        // итог = уже начисленное на текущий момент (НЕ бесконечность)
        val accrued = accruedInterestCents(dep, ref)
        assertTrue(accrued > 0L && accrued < Long.MAX_VALUE / 2, "accrued=$accrued")
        // бессрочный + «в конце срока» -> помесячно
        val atEndIndef = percent("d2", Kind.INCOME, "Вклад", 120_000, 12.0, AccrualMode.AT_END, SimpleDate(2026, 1, 1), null)
        assertEquals(1_200, interestCentsInMonth(atEndIndef, YearMonth(2027, 3), ref))
    }

    // -------------------- Кредит/расход + проценты --------------------

    @Test
    fun loanPercent_interestAddsToExpense() {
        val loan = percent("l", Kind.EXPENSE, "Кредит", 100_000_00, 12.0, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), SimpleDate(2027, 1, 1))
        assertEquals(1_200_000, accruedInterestCents(loan, ref))        // за весь срок
        val t = totals(listOf(loan), ref)
        assertEquals(0, t.expenseBaseCents)                              // тело кредита не расход
        assertEquals(100_000, t.expenseInterestCents)                    // помесячно: 10000000*0.12/12
        assertEquals(-100_000, t.totalCents)
    }

    // -------------------- Граничные случаи --------------------

    @Test
    fun leapYearFebruary_days() {
        assertEquals(29, daysInMonth(2024, 2))
        assertEquals(28, daysInMonth(2026, 2))
        assertTrue(isLeapYear(2024)); assertTrue(!isLeapYear(2026)); assertTrue(!isLeapYear(1900)); assertTrue(isLeapYear(2000))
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
        val dep = percent("d", Kind.INCOME, "Вклад", 100_000, 12.0, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), SimpleDate(2026, 2, 1))
        assertEquals(1_000, accruedInterestCents(dep, ref))
    }

    @Test
    fun zeroRate_noInterest() {
        val dep = percent("d", Kind.INCOME, "Вклад", 100_000, 0.0, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), SimpleDate(2027, 1, 1))
        assertEquals(0, accruedInterestCents(dep, ref))
    }

    @Test
    fun emptyTable_zeroTotals() {
        val t = totals(emptyList(), ref)
        assertEquals(0, t.totalCents); assertEquals(0, forecastNextMonthCents(emptyList(), ref))
    }

    @Test
    fun monthlySchedule_range() {
        val rows = listOf(income(amountCents = 10_000))
        val sched = monthlySchedule(rows, YearMonth(2026, 12), YearMonth(2027, 2), ref)
        assertEquals(3, sched.size); assertTrue(sched.all { it.incomeCents == 10_000L }); assertEquals(YearMonth(2027, 2), sched.last().month)
    }

    @Test
    fun monthsBetween_basic() {
        assertEquals(12, monthsBetween(YearMonth(2026, 1), YearMonth(2027, 1)))
        assertEquals(0, monthsBetween(YearMonth(2026, 1), YearMonth(2026, 1)))
        assertEquals(0, monthsBetween(YearMonth(2026, 5), YearMonth(2026, 1)))
    }

    // -------------------- Ошибочные сценарии --------------------

    @Test
    fun validation_flagsProblems() {
        val bad = Entry(
            id = "x", kind = Kind.INCOME, name = "  ", amountCents = -5,
            periodicity = Periodicity.ONE_TIME, startDate = null,
            hasPercent = true, annualRatePercent = -1.0, accrualMode = AccrualMode.MONTHLY, endDate = null
        )
        val errs = validate(bad)
        assertTrue(errs.isNotEmpty())
        assertTrue(errs.any { it.startsWith("name") })
        assertTrue(errs.any { it.startsWith("amount") })
        assertTrue(errs.any { it.startsWith("startDate") })
        assertTrue(errs.any { it.startsWith("annualRatePercent") })
        assertTrue(validateAll(listOf(bad)).containsKey("x"))
        assertTrue(validate(income()).isEmpty())
    }

    @Test
    fun validation_endDateBeforeStart_rejected() {
        val bad = percent("x", Kind.INCOME, "Вклад", 100_000, 5.0, AccrualMode.MONTHLY, SimpleDate(2026, 6, 1), SimpleDate(2026, 1, 1))
        assertTrue(validate(bad).any { it.startsWith("endDate") })
    }

    @Test
    fun parseRub_rejectsGarbage() {
        assertEquals(123_456, parseRubToCents("1234,56")); assertEquals(123_456, parseRubToCents("1234.56"))
        assertEquals(123_400, parseRubToCents("1234")); assertEquals(-100, parseRubToCents("-1,00")); assertEquals(100, parseRubToCents("+1,00"))
        assertNull(parseRubToCents("")); assertNull(parseRubToCents("abc")); assertNull(parseRubToCents("1,2,3")); assertNull(parseRubToCents("1.2.3"))
    }

    @Test
    fun json_roundTrip() {
        val rows = listOf(
            income(id = "a", name = "Зарплата \"в кавычках\"", amountCents = 123_456, startDate = SimpleDate(2026, 1, 1)),
            percent("b", Kind.EXPENSE, "Ипотека\n2 строка", 100_000_00, 9.5, AccrualMode.DAILY, SimpleDate(2026, 3, 10), SimpleDate(2046, 3, 10))
        )
        assertEquals(rows, entriesFromJson(entriesToJson(rows)))
    }

    @Test
    fun json_migratesOldTermMonths_andPercentStartDate() {
        val old = """
            [{"id":"x","kind":"INCOME","name":"Вклад","amountCents":100000,"periodicity":"ONE_TIME",
              "startDate":"2026-01-01","hasPercent":true,"annualRatePercent":12.0,"accrualMode":"MONTHLY",
              "termMonths":12,"percentStartDate":"2026-01-01"}]
        """.trimIndent()
        val back = entriesFromJson(old)
        assertEquals(1, back.size)
        val e = back[0]
        assertEquals(SimpleDate(2027, 1, 1), e.endDate)   // termMonths=12 -> endDate
        assertEquals(SimpleDate(2026, 1, 1), e.startDate) // percentStartDate -> startDate
        // бессрочный если нет termMonths/endDate
        val noTerm = entriesFromJson("""[{"id":"y","kind":"INCOME","name":"n","amountCents":1,"periodicity":"ONE_TIME","startDate":"2026-01-01","hasPercent":true,"annualRatePercent":5.0,"accrualMode":"MONTHLY"}]""")
        assertNull(noTerm[0].endDate)
    }

    @Test
    fun json_brokenInput_returnsEmpty() {
        assertTrue(entriesFromJson("not json").isEmpty()); assertTrue(entriesFromJson("{").isEmpty())
        assertTrue(entriesFromJson("[{\"id\":}]").isEmpty()); assertTrue(entriesFromJson("").isEmpty())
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
        assertEquals(rows.size, back.size); assertEquals(rows[0].name, back[0].name); assertEquals(rows[1].name, back[1].name); assertEquals(rows[0].amountCents, back[0].amountCents)
    }

    @Test
    fun formatRub_basic() {
        assertEquals("1 234,56 ₽", formatRub(123_456)); assertEquals("-1 234,56 ₽", formatRub(-123_456))
        assertEquals("0,00 ₽", formatRub(0)); assertEquals("100,00 ₽", formatRub(10_000))
    }

    @Test
    fun floorDivMod_negative() {
        assertEquals(-1, floorDiv(-1, 12)); assertEquals(11, floorMod(-1, 12)); assertEquals(YearMonth(2026, 12), YearMonth(2027, 1).plusMonths(-1))
    }

    /** Регрессия: вклад 1 000 000 ₽ под 14,7% = 12 250 ₽/мес, а не 24 500 (тело не должно добавляться каждый месяц). */
    @Test
    fun monthlyPercentRow_principalAddedOnce() {
        val dep = percent(
            "d", Kind.INCOME, "Вклад", 100_000_000, 14.7, AccrualMode.MONTHLY,
            SimpleDate(2026, 1, 1), SimpleDate(2027, 1, 1), periodicity = Periodicity.MONTHLY
        )
        // 1 000 000 ₽ * 0,147 / 12 = 12 250 ₽ = 1 225 000 коп.
        assertEquals(1_225_000, interestCentsInMonth(dep, YearMonth(2026, 12), ref))
        assertEquals(1_225_000, monthlyInterestCents(dep, YearMonth(2026, 12), ref))
        assertEquals(1_225_000, totals(listOf(dep), ref).incomeInterestCents)
    }

    @Test
    fun totals_fourMonthlyFields_areConsistentAndExcludeDepositBody() {
        val rows = listOf(
            income(amountCents = 100_000),
            expense(amountCents = 40_000),
            percent("d", Kind.INCOME, "Вклад", 100_000_000, 14.7, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), null)
        )
        val t = totals(rows, ref)
        assertEquals(t.startBalanceCents + t.monthIncomeCents - t.monthExpenseCents, t.endBalanceCents)
        // доход месяца: 1000,00 обычный доход + 122,50 проценты (12 250 ₽? нет: 100000000 коп * 0.147/12 = 1 225 000 коп = 12 250 ₽)
        assertEquals(100_000 + 1_225_000, t.monthIncomeCents)
        assertEquals(40_000, t.monthExpenseCents)
        // тело вклада (100 000 000 коп) НЕ попадает ни в доходы, ни в расходы
        assertTrue(t.monthIncomeCents < 100_000_000L)
    }

    /**
     * Сценарий пользователя: вклад 1 000 000 ₽ @14,7% помесячно с 26.11.2026; расходы 10 000 и 15 000
     * ежемесячно с 01.12.2026. За 2026-12:
     * в начале = 1 000 000 + 1 610,96 (4 дня ноября: 1000000*0,147*4/365); доходы = 12 250; расходы = 25 000;
     * в конце = 1 001 610,96 + 12 250 − 25 000 = 988 860,96.
     */
    @Test
    fun userScenario_novDeposit_decExpenses() {
        val rows = listOf(
            percent("d", Kind.INCOME, "Вклад", 100_000_000, 14.7, AccrualMode.MONTHLY, SimpleDate(2026, 11, 26), null, periodicity = Periodicity.MONTHLY),
            expense(id = "e1", name = "Расход 1", amountCents = 1_000_000, startDate = SimpleDate(2026, 12, 1)),
            expense(id = "e2", name = "Расход 2", amountCents = 1_500_000, startDate = SimpleDate(2026, 12, 1))
        )
        // 4 дня ноября
        assertEquals(161_096, interestCentsInMonth(rows[0], YearMonth(2026, 11), YearMonth(2026, 12)))
        val t = totals(rows, YearMonth(2026, 12))
        assertEquals(100_161_096, t.startBalanceCents)   // 1 001 610,96 ₽
        assertEquals(1_225_000, t.monthIncomeCents)       // 12 250 ₽
        assertEquals(2_500_000, t.monthExpenseCents)      // 25 000 ₽
        assertEquals(98_886_096, t.endBalanceCents)       // 988 860,96 ₽
    }

    /** Месяц закрытия вклада должен учитываться: 1 400 000 ₽ @14% до 16.12 -> 15 дней декабря. */
    @Test
    fun closingMonth_countsPartialInterest() {
        val dep = percent("d", Kind.INCOME, "Вера Фин. Вклад1", 140_000_000, 14.0, AccrualMode.AT_END, SimpleDate(2026, 9, 16), SimpleDate(2026, 12, 16), periodicity = Periodicity.MONTHLY)
        // 15 дней: 140000000*0,14*15/365 = 805 479,45 -> 805 479 коп. = 8 054,79 ₽
        assertEquals(805_479, monthlyInterestCents(dep, YearMonth(2026, 12), ref))
        assertTrue(monthlyInterestCents(dep, YearMonth(2026, 12), ref) > 0L)
        // AT_END выплачивает всё в декабре, и эта сумма положительна
        assertTrue(interestCentsInMonth(dep, YearMonth(2026, 12), ref) > 0L)
        assertEquals(accruedInterestCents(dep, ref), interestCentsInMonth(dep, YearMonth(2026, 12), ref))
    }

    /** «%/мес» не зависит от режима: вне месяцев открытия/закрытия это годовая/12 даже для DAILY. */
    @Test
    fun percentPerMonth_ignoresAccrualModeForFullMonth() {
        val daily = percent("d", Kind.INCOME, "Ежедневный", 100_000_000, 13.0, AccrualMode.DAILY, SimpleDate(2026, 9, 1), SimpleDate(2027, 1, 1), periodicity = Periodicity.MONTHLY)
        // декабрь не месяц открытия/закрытия -> 100000000*0,13/12 = 1 083 333,33 -> 1 083 333
        assertEquals(1_083_333, monthlyInterestCents(daily, YearMonth(2026, 12), ref))
    }

    /** AT_END: проценты попадают в доход месяца закрытия (16.12), а не размазываются по месяцам. */
    @Test
    fun atEnd_closingMonth_interestInDecemberTotals() {
        val dep = percent("d", Kind.INCOME, "Вера Фин. Вклад1", 140_000_000, 14.0, AccrualMode.AT_END, SimpleDate(2026, 9, 16), SimpleDate(2026, 12, 16), periodicity = Periodicity.MONTHLY)
        val dec = totals(listOf(dep), YearMonth(2026, 12))
        // 48 239,26 ₽ = сент(14 дн) + окт + ноя + дек(15 дн)
        assertEquals(4_823_926, dec.monthIncomeCents)
        assertEquals(dec.startBalanceCents + dec.monthIncomeCents - dec.monthExpenseCents, dec.endBalanceCents)
        // в октябре выплаты нет
        assertEquals(0, totals(listOf(dep), YearMonth(2026, 10)).monthIncomeCents)
    }

    /** Вклад, открытый в текущем месяце, входит в «Сумму в начале» и в «Сумму в конце». */
    @Test
    fun startBalance_includesDepositOpenedThisMonth() {
        val dep = percent("d", Kind.INCOME, "Вера ВБ Накоп.", 6_300_400, 13.0, AccrualMode.MONTHLY, SimpleDate(2026, 12, 5), null, periodicity = Periodicity.MONTHLY)
        val t = totals(listOf(dep), ref)
        assertEquals(6_300_400, t.startBalanceCents)
        assertEquals(t.startBalanceCents + t.monthIncomeCents - t.monthExpenseCents, t.endBalanceCents)
        assertEquals(t.endBalanceCents, balanceAtEndCents(listOf(dep), ref, ref))
    }

    @Test
    fun monthlyBalances_runningRemainder() {
        val rows = listOf(income(amountCents = 10_000, startDate = SimpleDate(2026, 1, 1)))
        val list = monthlyBalances(rows, YearMonth(2026, 12), YearMonth(2027, 2), ref)
        assertEquals(3, list.size)
        assertEquals(120_000, list[0].endBalanceCents)   // янв..дек
        assertEquals(130_000, list[1].endBalanceCents)
        assertEquals(140_000, list[2].endBalanceCents)
    }

    @Test
    fun defaultSort_incomeAlphabeticalThenExpense() {
        val rows = listOf(
            expense(name = "Я", id = "e2"),
            income(name = "Б", id = "i2"),
            income(name = "А", id = "i1"),
            expense(name = "А", id = "e1")
        )
        val sorted = sortedEntries(rows)
        assertEquals(listOf("А", "Б", "А", "Я"), sorted.map { it.name })
        assertEquals(listOf(Kind.INCOME, Kind.INCOME, Kind.EXPENSE, Kind.EXPENSE), sorted.map { it.kind })
    }

    @Test
    fun moveEntry_changesOrderAndIsBounded() {
        val rows = listOf(
            income(name = "А", id = "a"),
            income(name = "Б", id = "b"),
            income(name = "В", id = "c")
        )
        val moved = moveEntry(rows, "c", -1)
        assertEquals(listOf("А", "В", "Б"), sortedEntries(moved).map { it.name })
        val moved2 = moveEntry(moved, "c", -1)
        assertEquals(listOf("В", "А", "Б"), sortedEntries(moved2).map { it.name })
        // на границе порядок не меняется
        assertEquals(sortedEntries(moved2), sortedEntries(moveEntry(moved2, "c", -1)))
    }

    @Test
    fun order_roundTripJsonAndCsv() {
        val row = income(id = "a", name = "Строка").copy(order = 7)
        assertEquals(7, entriesFromJson(entriesToJson(listOf(row)))[0].order)
        val csv = entriesToCsv(listOf(row))
        assertEquals(7, entriesFromCsv(csv) { "gen" }[0].order)
    }

    @Test
    fun balanceAtStart_accumulatesPastMonths() {
        val rows = listOf(
            income(amountCents = 10_000, startDate = SimpleDate(2026, 1, 1))   // ежемесячно с января
        )
        // на начало декабря 2026: 11 месяцев (янв..ноя) по 10 000
        assertEquals(110_000, balanceAtStartCents(rows, YearMonth(2026, 12)))
        // на начало января: 0
        assertEquals(0, balanceAtStartCents(rows, YearMonth(2026, 1)))
    }

    @Test
    fun strictDateAndMonthParsing_rejectsTrailingGarbage() {
        assertNull(SimpleDate.parse("2026-12-15xyz"))
        assertNull(SimpleDate.parse("2026-12-1"))
        assertNull(YearMonth.parse("2026-12-01"))
        assertNull(YearMonth.parse("2026-12x"))
        assertEquals(SimpleDate(2026, 12, 15), SimpleDate.parse("2026-12-15"))
        assertEquals(YearMonth(2026, 12), YearMonth.parse("2026-12"))
    }

    @Test
    fun parseRub_rejectsTooManyFractionDigitsAndOverflow() {
        assertNull(parseRubToCents("1.234"))
        assertNull(parseRubToCents("1,999"))
        assertEquals(100, parseRubToCents("1.0"))
        assertNull(parseRubToCents("9223372036854775807"))
    }

    @Test
    fun json_deepNesting_returnsEmptyWithoutCrash() {
        val deep = "[".repeat(5000) + "]".repeat(5000)
        assertTrue(entriesFromJson(deep).isEmpty())
        assertNull(Json.parse(deep))
    }

    @Test
    fun validation_rejectsNonFiniteRate() {
        val bad = percent("x", Kind.INCOME, "Вклад", 100_000, Double.POSITIVE_INFINITY, AccrualMode.MONTHLY, SimpleDate(2026, 1, 1), null)
        assertTrue(validate(bad).any { it.startsWith("annualRatePercent") })
        val nan = bad.copy(annualRatePercent = Double.NaN)
        assertTrue(validate(nan).any { it.startsWith("annualRatePercent") })
    }

    @Test
    fun validateAll_flagsDuplicateIds_andNormalizeIds_fixesThem() {
        val rows = listOf(income(id = "same", name = "A"), income(id = "same", name = "B"), income(id = "", name = "C"))
        val errors = validateAll(rows)
        assertTrue(errors["same"]?.any { it.startsWith("id") } == true)
        assertTrue(errors[""]?.any { it.startsWith("id") } == true)
        var counter = 0
        val fixed = normalizeIds(rows) { "new${counter++}" }
        assertEquals(3, fixed.map { it.id }.toSet().size)
        assertEquals(listOf("A", "B", "C"), fixed.map { it.name })
        assertTrue(validateAll(fixed).isEmpty())
    }

    @Test
    fun principalCentsInMonth_withActuals_matchesMonthlyOverride() {
        val row = income(id = "s", amountCents = 10_000, startDate = SimpleDate(2026, 1, 1))
            .copy(actuals = mapOf("2026-02" to 20_000L, "2026-12" to 5_000L, "bad" to 1L))
        // янв 10000 + фев 20000 + мар..ноя 9*10000 = 120000
        assertEquals(120_000, principalCentsInMonth(row, YearMonth(2026, 11), ref))
        assertEquals(125_000, principalCentsInMonth(row, YearMonth(2026, 12), ref))
        assertEquals(0, principalCentsInMonth(row, YearMonth(2025, 12), ref))
    }

    @Test
    fun monthlyBalances_matchesExplicitBalanceAtEnd_forEveryMonth() {
        val rows = listOf(
            percent("d", Kind.INCOME, "Вклад", 100_000_000, 14.7, AccrualMode.MONTHLY, SimpleDate(2026, 11, 26), null, periodicity = Periodicity.MONTHLY),
            expense(id = "e1", name = "Расход", amountCents = 1_000_000, startDate = SimpleDate(2026, 12, 1))
        )
        val list = monthlyBalances(rows, YearMonth(2026, 12), YearMonth(2027, 3), YearMonth(2026, 12))
        assertEquals(4, list.size)
        val from = YearMonth(2026, 12)
        for ((i, item) in list.withIndex()) {
            val m = from.plusMonths(i)
            assertEquals(balanceAtEndCents(rows, m, YearMonth(2026, 12)), item.endBalanceCents, "month $m")
            assertEquals(monthFlow(rows, m, YearMonth(2026, 12)), item.flow, "flow $m")
        }
    }

    @Test
    fun isCompletedRow_main_boundary_error() {
        val ref = YearMonth(2027, 1)
        // основной: окончание в прошлом месяце -> завершена
        val closedDec = income(id = "a", name = "Вклад").copy(endDate = SimpleDate(2026, 12, 31))
        assertTrue(isCompletedRow(closedDec, ref))
        // граничные: окончание в текущем месяце / будущем / ровно начало текущего месяца -> не завершена
        val endsThisMonth = income(id = "b", name = "Вклад").copy(endDate = SimpleDate(2027, 1, 1))
        val endsNextMonth = income(id = "c", name = "Вклад").copy(endDate = SimpleDate(2027, 2, 1))
        assertFalse(isCompletedRow(endsThisMonth, ref))
        assertFalse(isCompletedRow(endsNextMonth, ref))
        // ошибочный/пустой: нет даты окончания -> не завершена
        val noEnd = income(id = "d", name = "Вклад").copy(endDate = null)
        assertFalse(isCompletedRow(noEnd, ref))
    }

    @Test
    fun displayMonthNetCents_atEndDeposit_showsMonthlyInterest_notZero() {
        val ref = YearMonth(2026, 2)
        val deposit = percent(
            id = "d", kind = Kind.INCOME, name = "Вклад", amountCents = 100_000_00, rate = 12.0,
            accrual = AccrualMode.AT_END, startDate = SimpleDate(2026, 1, 1), endDate = SimpleDate(2026, 3, 31),
            periodicity = Periodicity.ONE_TIME
        )
        // основной: AT_END в не-конечном месяце — в месяц-итоге (interestCentsInMonth) 0, но в отображении есть %/мес
        assertEquals(0L, interestCentsInMonth(deposit, ref, ref))
        val monthly = monthlyInterestCents(deposit, ref, ref)
        assertTrue(monthly > 0L)
        assertEquals(monthly, displayMonthNetCents(listOf(deposit), ref))
        // граничный: месяц выплаты — display показывает помесячный расчёт (не lump sum)
        val endMonth = YearMonth(2026, 3)
        assertEquals(monthlyInterestCents(deposit, endMonth, endMonth), displayMonthNetCents(listOf(deposit), endMonth))
        assertTrue(interestCentsInMonth(deposit, endMonth, endMonth) > monthlyInterestCents(deposit, endMonth, endMonth))
        // ошибочный/пустой: не процентная строка — как обычный вклад месяца
        val plain = income(id = "p", name = "Зарплата", amountCents = 50_00, startDate = SimpleDate(2026, 1, 1))
        assertEquals(50_00, displayMonthNetCents(listOf(plain), ref))
    }
}

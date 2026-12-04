package moneystat.core

internal actual fun currentToday(): SimpleDate {
    val d = java.time.LocalDate.now()
    return SimpleDate(d.year, d.monthValue, d.dayOfMonth)
}

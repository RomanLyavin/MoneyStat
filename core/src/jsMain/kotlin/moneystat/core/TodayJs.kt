package moneystat.core

internal actual fun currentToday(): SimpleDate {
    val d = kotlin.js.Date()
    return SimpleDate(d.getFullYear(), d.getMonth() + 1, d.getDate())
}

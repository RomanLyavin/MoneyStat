package moneystat.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moneystat.core.*
import java.io.File
import java.util.UUID

/** Простое локальное хранилище JSON-файла внутри приложения. */
class EntryStore(private val file: File) {
    fun load(): List<Entry> = try {
        if (file.exists()) entriesFromJson(file.readText()) else emptyList()
    } catch (e: Throwable) {
        emptyList()
    }

    fun save(rows: List<Entry>) {
        try { file.writeText(entriesToJson(rows)) } catch (e: Throwable) { /* ignore */ }
    }
}

class MoneyStatViewModel : ViewModel() {

    private var store: EntryStore? = null

    private val _rows = MutableStateFlow<List<Entry>>(emptyList())
    val rows: StateFlow<List<Entry>> = _rows.asStateFlow()

    private val _reference = MutableStateFlow(YearMonth(1970, 1))
    val reference: StateFlow<YearMonth> = _reference.asStateFlow()

    init {
        _reference.value = YearMonth.now()
    }

    fun init(filesDir: File) {
        val s = EntryStore(File(filesDir, "moneystat.json"))
        store = s
        _rows.value = s.load()
    }

    val currentTotals: Totals
        get() = totals(_rows.value, _reference.value)

    val forecastNextMonth: Long
        get() = forecastNextMonthCents(_rows.value, _reference.value)

    fun monthBalances(months: Int): List<MonthBalance> =
        monthlyBalances(_rows.value, _reference.value, _reference.value.plusMonths(months - 1), _reference.value)

    fun interestFor(row: Entry): Long = monthlyInterestCents(row, _reference.value, _reference.value)

    fun validateRow(row: Entry): List<String> = validate(row)

    fun add(row: Entry) {
        val withId = if (row.id.isBlank()) row.copy(id = UUID.randomUUID().toString()) else row
        _rows.value = _rows.value + withId
        persist()
    }

    fun move(id: String, delta: Int) {
        _rows.value = moveEntry(_rows.value, id, delta)
        persist()
    }

    fun update(row: Entry) {
        _rows.value = _rows.value.map { if (it.id == row.id) row else it }
        persist()
    }

    fun remove(id: String) {
        _rows.value = _rows.value.filterNot { it.id == id }
        persist()
    }

    fun clear() {
        _rows.value = emptyList()
        persist()
    }

    private fun persist() {
        val s = store ?: return
        viewModelScope.launch { s.save(_rows.value) }
    }

    // ---------------- импорт/экспорт ----------------

    fun exportJson(): String = entriesToJson(_rows.value)
    fun exportCsv(): String = entriesToCsv(_rows.value)

    fun importJson(text: String): Boolean {
        val parsed = try { entriesFromJson(text) } catch (e: Throwable) { emptyList() }
        if (parsed.isEmpty() && text.isNotBlank()) return false
        _rows.value = parsed
        persist()
        return true
    }

    fun importCsv(text: String): Boolean {
        val parsed = try { entriesFromCsv(text) { UUID.randomUUID().toString() } } catch (e: Throwable) { emptyList() }
        if (parsed.isEmpty() && text.isNotBlank()) return false
        _rows.value = parsed
        persist()
        return true
    }
}

private fun YearMonth.Companion.now(): YearMonth {
    val cal = java.util.Calendar.getInstance()
    return YearMonth(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1)
}

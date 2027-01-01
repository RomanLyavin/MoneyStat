package moneystat.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moneystat.core.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Локальное хранилище JSON-файла с атомарной записью и резервной копией. */
class EntryStore(private val file: File) {
    private val backup = File(file.parentFile, file.name + ".bak")
    private val temp = File(file.parentFile, file.name + ".tmp")

    data class LoadResult(val rows: List<Entry>, val warning: String? = null)

    fun load(): LoadResult {
        val mainText = try { if (file.exists()) file.readText() else null } catch (e: Throwable) { null }
        val mainRows = parseRows(mainText)
        if (mainRows != null) return LoadResult(mainRows)
        val backupText = try { if (backup.exists()) backup.readText() else null } catch (e: Throwable) { null }
        val backupRows = parseRows(backupText)
        if (backupRows != null) {
            return LoadResult(backupRows, "Основной файл повреждён — загружена резервная копия")
        }
        val warning = when {
            file.exists() && mainText == null -> "Не удалось прочитать файл данных"
            mainText != null -> "Файл данных повреждён"
            else -> null
        }
        return LoadResult(emptyList(), warning)
    }

    private fun parseRows(text: String?): List<Entry>? {
        if (text == null) return null
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val rows = try { entriesFromJson(trimmed) } catch (e: Throwable) { return null }
        if (rows.isEmpty() && trimmed != "[]") return null
        return rows
    }

    /** Бросает исключение при ошибке записи — вызывающий код показывает сообщение пользователю. */
    fun save(rows: List<Entry>) {
        val data = entriesToJson(rows)
        val parent = file.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        temp.writeText(data)
        if (file.exists()) {
            try { file.copyTo(backup, overwrite = true) } catch (e: Throwable) { /* бэкап не критичен */ }
        }
        try {
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (e: Throwable) {
            if (!temp.renameTo(file)) {
                file.writeText(data)
                temp.delete()
            }
        }
    }
}

class MoneyStatViewModel : ViewModel() {

    data class ImportPreview(
        val rows: List<Entry>,
        val total: Int,
        val rejected: Int,
        val csv: Boolean
    )

    private var store: EntryStore? = null
    private var initStarted = false
    private val writeMutex = Mutex()

    private val _rows = MutableStateFlow<List<Entry>>(emptyList())
    val rows: StateFlow<List<Entry>> = _rows.asStateFlow()

    private val _reference = MutableStateFlow(YearMonth(1970, 1))
    val reference: StateFlow<YearMonth> = _reference.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    // Ожидающий экспорт/импорт хранится в ViewModel, чтобы пережить поворот экрана.
    var pendingExportName: String? = null
    var pendingExportMime: String = "application/json"
    var pendingExportData: String? = null
    var pendingImportIsCsv: Boolean = false

    init {
        _reference.value = YearMonth.now()
    }

    fun init(filesDir: File) {
        if (initStarted) return
        initStarted = true
        val s = EntryStore(File(filesDir, "moneystat.json"))
        store = s
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { s.load() }
            _rows.value = result.rows
            if (result.warning != null) _message.value = result.warning
            _loaded.value = true
        }
    }

    fun consumeMessage() { _message.value = null }

    private fun activeRows(): List<Entry> = _rows.value.filter { !isCompletedRow(it, _reference.value) }

    val currentTotals: Totals
        get() = totals(activeRows(), _reference.value)

    val forecastNextMonth: Long
        get() = forecastNextMonthCents(activeRows(), _reference.value)

    fun monthBalances(months: Int): List<MonthBalance> =
        monthBalances(_reference.value, _reference.value.plusMonths(months - 1))

    fun monthBalances(from: YearMonth, to: YearMonth): List<MonthBalance> {
        // Фильтр по месяцу просмотра: закрытый в дек. вклад виден в дек., но не в янв.
        val out = ArrayList<MonthBalance>()
        var cur = from
        var guard = 0
        while (cur <= to && guard < 1000) {
            val monthRows = _rows.value.filter { !isCompletedRow(it, cur) }
            val flow = monthFlow(monthRows, cur, _reference.value)
            val end = balanceAtEndCents(monthRows, cur, _reference.value)
            out.add(MonthBalance(flow, end))
            cur = cur.plusMonths(1); guard++
        }
        return out
    }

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
        val snapshot = _rows.value
        viewModelScope.launch {
            try {
                writeMutex.withLock {
                    withContext(Dispatchers.IO) { s.save(snapshot) }
                }
            } catch (e: Throwable) {
                _message.value = "Не удалось сохранить данные: ${e.message ?: "ошибка записи"}"
            }
        }
    }

    // ---------------- импорт/экспорт ----------------

    fun exportJson(): String = entriesToJson(_rows.value)
    fun exportCsv(): String = entriesToCsv(_rows.value)

    /** Разбирает и валидирует файл, не меняя текущие данные. null — файл не удалось разобрать. */
    fun prepareImport(text: String, csv: Boolean): ImportPreview? {
        if (text.length > MAX_IMPORT_CHARS) return null
        val parsed = try {
            if (csv) entriesFromCsv(text) { UUID.randomUUID().toString() }
            else entriesFromJson(text)
        } catch (e: Throwable) {
            emptyList()
        }
        if (parsed.isEmpty() && text.isNotBlank() && text.trim() != "[]") return null
        val normalized = normalizeIds(parsed) { UUID.randomUUID().toString() }
        val valid = normalized.filter { validate(it).isEmpty() }
        val rejected = normalized.size - valid.size
        if (valid.isEmpty() && normalized.isNotEmpty()) return null
        return ImportPreview(rows = valid, total = normalized.size, rejected = rejected, csv = csv)
    }

    fun pendingExport(): Triple<String, String, String>? {
        val data = pendingExportData ?: return null
        val name = pendingExportName ?: "moneystat.json"
        val mime = pendingExportMime
        pendingExportData = null
        pendingExportName = null
        return Triple(name, mime, data)
    }

    fun applyImport(preview: ImportPreview) {
        _rows.value = preview.rows
        persist()
    }

    companion object {
        private const val MAX_IMPORT_CHARS = 5_000_000
    }
}

private fun YearMonth.Companion.now(): YearMonth {
    val cal = java.util.Calendar.getInstance()
    return YearMonth(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1)
}

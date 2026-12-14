package moneystat.web

import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.window
import moneystat.core.*
import org.w3c.dom.*
import org.w3c.dom.events.Event
import org.w3c.dom.url.URL
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag
import org.w3c.files.FileReader
import kotlin.js.Date

private const val STORAGE_KEY = "moneystat.entries"
private const val DARK_KEY = "moneystat.dark"
private var rows: MutableList<Entry> = mutableListOf()
private var months = 3
private var addExpanded = false
private var editingId: String? = null
private var dark = false
private var expandedFolders = mutableSetOf<String>()

private fun currentMonth(): YearMonth { val d = Date(); return YearMonth(d.getFullYear(), d.getMonth() + 1) }

fun main() {
    rows = load().toMutableList()
    dark = try { localStorage.getItem(DARK_KEY) == "1" } catch (e: Throwable) { false }
    applyDark()
    render()
}

private fun load(): List<Entry> {
    val raw = try { localStorage.getItem(STORAGE_KEY) } catch (e: Throwable) { null } ?: return emptyList()
    return try { entriesFromJson(raw) } catch (e: Throwable) { emptyList() }
}

private fun save() { try { localStorage.setItem(STORAGE_KEY, entriesToJson(rows)) } catch (e: Throwable) {} }
private fun applyDark() { document.documentElement?.setAttribute("data-theme", if (dark) "dark" else "light") }

// -------------------- рендер --------------------

private fun render() {
    val app = document.getElementById("app") as? HTMLElement ?: return
    val ref = currentMonth()
    val t = totals(rows, ref)
    val forecast = forecastNextMonthCents(rows, ref)
    val next = ref.plusMonths(1)
    val sched = monthlyBalances(rows, ref, ref.plusMonths(months - 1), ref)
    val editing = editingId?.let { id -> rows.firstOrNull { it.id == id } }

    val html = StringBuilder()

    html.append("<div class='card row-between'>")
    html.append("<div><h1 style='margin:0;font-size:20px'>MoneyStat</h1><div class='muted'>Учёт финансов · рубли</div></div>")
    html.append("<label class='inline'><input type='checkbox' id='darkToggle' ${if (dark) "checked" else ""}> тёмная тема</label>")
    html.append("</div>")

    // (1) Итого за текущий месяц
    html.append("<div class='card'><h2>Итого за ${ref.year}-${pad(ref.month)}</h2><div class='totals'>")
    html.append(box("Сумма в начале", formatRub(t.startBalanceCents), null))
    html.append(box("Доходы", formatRub(t.monthIncomeCents), "income"))
    html.append(box("Расходы", formatRub(t.monthExpenseCents), "expense"))
    html.append(box("Сумма в конце", formatRub(t.endBalanceCents), null))
    html.append("</div></div>")

    // (2) Движение по месяцам
    html.append("<div class='card'>")
    html.append("<div class='row-between'><h2 style='margin:0'>Движение по месяцам</h2><div class='toolbar' style='margin:0'>")
    for (n in listOf(3, 6, 12)) html.append("<button type='button' class='secondary chip ${if (months == n) "chip-on" else ""}' data-months='$n'>$n</button>")
    html.append("</div></div><div class='table-wrap'>")
    html.append("<table><thead><tr><th>Месяц</th><th class='num'>Доходы</th><th class='num'>Расходы</th><th class='num'>Итого</th><th class='num'>Остаток</th></tr></thead><tbody>")
    for (m in sched) {
        val cls = if (m.flow.netCents >= 0) "income" else "expense"
        html.append("<tr><td class='nowrap'>${m.flow.month.year}-${pad(m.flow.month.month)}</td>")
        html.append("<td class='num income'>${formatRub(m.flow.incomeCents)}</td>")
        html.append("<td class='num expense'>${formatRub(m.flow.expenseCents)}</td>")
        html.append("<td class='num $cls'>${formatRub(m.flow.netCents)}</td>")
        html.append("<td class='num'>${formatRub(m.endBalanceCents)}</td></tr>")
    }
    html.append("</tbody></table></div><div class='muted' style='margin-top:8px'>Прогноз на ${next.year}-${pad(next.month)}: ${formatRub(forecast)}</div></div>")

    // (2) Добавить строку (свёрнуто) + редактирование
    html.append("<div class='card'>")
    html.append("<button type='button' class='ghost wide' id='toggleAdd'>${if (editing != null) "Редактировать строку" else "Добавить строку"} ${if (addExpanded) "▾" else "▸"}</button>")
    if (addExpanded) html.append(formHtml(editing))
    html.append("</div>")

    // (4) Детально + экспорт/импорт
    html.append("<div class='card'><h2>Детально</h2>")
    if (rows.isEmpty()) {
        html.append("<p class='muted'>Пока пусто. Добавьте доход или расход выше.</p>")
    } else {
        fun renderGroup(g: EntryGroup, level: Int) {
            val pad = 12 * level
            val key = g.path
            html.append("<div class='folder' style='margin-left:${pad}px'>")
            html.append("<div class='row-between folder-row'><span class='folder-name'>${escapeHtml(g.name)}</span><span class='num nowrap'>${formatRub(g.netCents)}</span><button type='button' class='secondary' data-folder-toggle='${escapeHtml(key)}'>${if (expandedFolders.contains(key)) "▾" else "▸"}</button></div>")
            if (expandedFolders.contains(key)) {
                for (child in g.children) renderGroup(child, level + 1)
                if (g.rows.isNotEmpty()) {
                    html.append("<div class='table-wrap'><table><thead><tr><th>Тип</th><th>Название</th><th class='num'>Сумма</th><th>Период.</th><th>Дата</th><th>Вид</th><th class='num'>%</th><th>Окончание</th><th class='num'>%/мес</th><th></th></tr></thead><tbody>")
                    for (r in g.rows) {
                        val interest = monthlyInterestCents(r, ref, ref)
                        val typeLabel = if (r.kind == Kind.INCOME) "<span class='income'>Доход</span>" else "<span class='expense'>Расход</span>"
                        val percLabel = if (r.kind == Kind.INCOME) "вклад" else "проценты"
                        val percBadge = if (r.hasPercent) "<span class='badge'>$percLabel</span>" else "<span class='muted'>—</span>"
                        val period = if (r.periodicity == Periodicity.MONTHLY) "ежемесячно" else "разово"
                        val endCol = if (r.hasPercent) (r.endDate?.toString() ?: "<span class='muted'>бессрочно</span>") else "<span class='muted'>—</span>"
                        val modeCol = if (r.actuals.isNotEmpty()) "<span class='badge'>факт ${r.actuals.size} мес</span>" else "<span class='muted'>план</span>"
                        html.append("<tr>")
                        html.append("<td class='nowrap'>$typeLabel</td><td>${escapeHtml(r.name)}</td><td class='num nowrap'>${formatRub(signedAmountCents(r))}</td><td class='nowrap'>$period</td>")
                        html.append("<td class='nowrap'>${r.startDate?.toString() ?: "<span class='muted'>—</span>"}</td><td class='nowrap'>$percBadge</td>")
                        html.append("<td class='num'>${if (r.hasPercent) num(r.annualRatePercent) else "<span class='muted'>—</span>"}</td>")
                        html.append("<td class='nowrap'>$endCol</td>")
                        html.append("<td class='num nowrap'>${formatRub(interest)}</td>")
                        html.append("<td class='nowrap'>$modeCol <button type='button' class='secondary' data-up='${escapeHtml(r.id)}'>▲</button> <button type='button' class='secondary' data-down='${escapeHtml(r.id)}'>▼</button> <button type='button' class='secondary' data-edit='${escapeHtml(r.id)}'>Изменить</button></td>")
                        html.append("</tr>")
                    }
                    html.append("</tbody></table></div>")
                }
            }
            html.append("</div>")
        }
        for (g in groupEntriesByFolder(rows, ref)) renderGroup(g, 0)
    }
    html.append("<div class='toolbar' style='margin-top:12px;margin-bottom:0'>")
    html.append("<button type='button' class='secondary' id='exportJson'>Экспорт JSON</button><button type='button' class='secondary' id='exportCsv'>Экспорт CSV</button>")
    html.append("<button type='button' class='secondary' id='importJson'>Импорт JSON</button><button type='button' class='secondary' id='importCsv'>Импорт CSV</button>")
    html.append("<input id='fileInput' type='file' style='display:none' accept='.json,.csv,application/json,text/csv'>")
    html.append("</div>")
    html.append("</div>")

    // (5) О программе / Поддержать / баг / обновления
    html.append(serviceCardHtml())

    app.innerHTML = html.toString()
    wireUp(app)
    wireService(app)
}

private fun formHtml(editing: Entry?): String {
    val kindIncome = (editing?.kind ?: Kind.INCOME) == Kind.INCOME
    val perMonthly = (editing?.periodicity ?: Periodicity.MONTHLY) == Periodicity.MONTHLY
    val hasPercent = editing?.hasPercent ?: false
    val accrual = editing?.accrualMode ?: AccrualMode.MONTHLY
    val actualsHtml = (editing?.actuals ?: emptyMap()).entries.sortedBy { it.key }.joinToString("") { (k, v) ->
        "<div class='row-between'><span class='muted'>$k: ${formatRub(v)}</span><button type='button' class='danger' data-actual-del='$k'>×</button></div>"
    }
    return """
<form id='addForm'>
  <label>Тип<select name='kind'><option value='INCOME' ${sel(kindIncome)}>Доход</option><option value='EXPENSE' ${sel(!kindIncome)}>Расход</option></select></label>
  <label>Название<input name='name' required placeholder='Например, зарплата' value='${escapeHtml(editing?.name ?: "")}'></label>
  <label>Сумма, ₽<input name='amount' required inputmode='decimal' placeholder='0,00' value='${escapeHtml(editing?.amountCents?.let { centsToRubString(it) } ?: "")}'></label>
  <label>Период.<select name='periodicity'><option value='MONTHLY' ${sel(perMonthly)}>Ежемесячно</option><option value='ONE_TIME' ${sel(!perMonthly)}>Разово</option></select></label>
  <label>Дата начала / дата<input name='startDate' type='date' value='${editing?.startDate?.toString() ?: ""}'></label>
  <label class='inline' style='grid-column:1/-1'><input type='checkbox' name='hasPercent' id='hasPercent' ${if (hasPercent) "checked" else ""}> Проценты (вклад / кредит)</label>
  <label>%<input name='rate' inputmode='decimal' placeholder='0' value='${escapeHtml(editing?.annualRatePercent?.let { num(it) } ?: "")}'></label>
  <label>Начисление<select name='accrual'>
      <option value='MONTHLY' ${sel(accrual == AccrualMode.MONTHLY)}>Помесячно</option>
      <option value='DAILY' ${sel(accrual == AccrualMode.DAILY)}>Ежедневно</option>
      <option value='AT_END' ${sel(accrual == AccrualMode.AT_END)}>В конце срока</option></select></label>
  <label>Дата окончания<input name='endDate' type='date' value='${editing?.endDate?.toString() ?: ""}'><span class='muted'>пусто = бессрочно</span></label>
  <label>Папка<input name='folder' placeholder='Например, Доходы/Вера' value='${escapeHtml(editing?.folder ?: "")}'></label>
  <div class='row'>
    <label style='flex:1'>Месяц факта<input name='actualMonth' placeholder='2026-12' value='${currentMonth()}'></label>
    <label style='flex:1'>Факт, ₽<input name='actualAmount' inputmode='decimal' placeholder='0,00'></label>
    <button type='button' class='secondary' id='addActual'>Записать факт</button>
  </div>
  <div class='row muted' style='flex-direction:column;align-items:stretch'>${if (actualsHtml.isBlank()) "Фактов пока нет (для месяцев без факта берётся план)." else actualsHtml}</div>
  <div class='row'><button type='submit'>${if (editing != null) "Сохранить" else "Добавить"}</button>
      ${if (editing != null) "<button type='button' class='secondary' id='cancelEdit'>Отмена</button><button type='button' class='danger' id='deleteEntry'>Удалить</button>" else ""}</div>
  <div class='err' id='formErr'></div>
</form>
""".trimIndent()
}

private fun sel(on: Boolean): String = if (on) "selected" else ""

private fun box(label: String, value: String, cls: String?): String =
    "<div class='box'><div class='label'>${escapeHtml(label)}</div><div class='value ${cls ?: ""}'>${escapeHtml(value)}</div></div>"

// -------------------- события --------------------

private fun wireUp(app: HTMLElement) {
    app.querySelector("#darkToggle")?.addEventListener("change", { ev: Event ->
        dark = (ev.target as? HTMLInputElement)?.checked ?: false
        try { localStorage.setItem(DARK_KEY, if (dark) "1" else "0") } catch (e: Throwable) {}
        applyDark(); render()
    })

    app.querySelector("#toggleAdd")?.addEventListener("click", { addExpanded = !addExpanded; if (!addExpanded) editingId = null; render() })

    val monthBtns = app.querySelectorAll("[data-months]")
    for (i in 0 until monthBtns.length) {
        val b = monthBtns.item(i) as? HTMLElement ?: continue
        val n = b.getAttribute("data-months")?.toIntOrNull() ?: continue
        b.addEventListener("click", { months = n; render() })
    }

    val editBtns = app.querySelectorAll("[data-edit]")
    for (i in 0 until editBtns.length) {
        val b = editBtns.item(i) as? HTMLElement ?: continue
        val id = b.getAttribute("data-edit") ?: continue
        b.addEventListener("click", { editingId = id; addExpanded = true; render() })
    }
    val folderToggles = app.querySelectorAll("[data-folder-toggle]")
    for (i in 0 until folderToggles.length) {
        val b = folderToggles.item(i) as? HTMLElement ?: continue
        val name = b.getAttribute("data-folder-toggle") ?: continue
        b.addEventListener("click", { if (expandedFolders.contains(name)) expandedFolders.remove(name) else expandedFolders.add(name); render() })
    }
    app.querySelector("#cancelEdit")?.addEventListener("click", { editingId = null; render() })

    for (attr in listOf("data-up", "data-down")) {
        val buttons = app.querySelectorAll("[$attr]")
        for (i in 0 until buttons.length) {
            val b = buttons.item(i) as? HTMLElement ?: continue
            val id = b.getAttribute(attr) ?: continue
            b.addEventListener("click", {
                rows = moveEntry(rows, id, if (attr == "data-up") -1 else 1).toMutableList()
                save(); render()
            })
        }
    }

    app.querySelector("#deleteEntry")?.addEventListener("click", {
        val id = editingId ?: return@addEventListener
        rows.removeAll { it.id == id }
        editingId = null; addExpanded = false
        save(); render()
    })

    val form = app.querySelector("#addForm") as? HTMLFormElement
    form?.let { f ->
        fun applyForm(extraActual: Pair<String, Long>? = null) {
            val err = app.querySelector("#formErr") as? HTMLElement
            when (val res = readForm(f, editingId)) {
                is FormResult.Err -> err?.textContent = res.message
                is FormResult.Ok -> {
                    var entry = res.entry
                    if (extraActual != null) entry = entry.copy(actuals = entry.actuals + extraActual)
                    val problems = validate(entry)
                    if (problems.isNotEmpty()) err?.textContent = problems.joinToString("; ")
                    else {
                        val idx = rows.indexOfFirst { it.id == entry.id }
                        if (idx >= 0) rows[idx] = entry else rows.add(entry)
                        editingId = entry.id; addExpanded = true
                        save(); render()
                    }
                }
            }
        }

        f.addEventListener("submit", { ev: Event -> ev.preventDefault(); applyForm() })
        app.querySelector("#addActual")?.addEventListener("click", {
            val month = (f.elements.namedItem("actualMonth") as? HTMLInputElement)?.value?.trim() ?: ""
            val amount = (f.elements.namedItem("actualAmount") as? HTMLInputElement)?.value?.trim() ?: ""
            val ym = YearMonth.parse(month)
            val cents = parseRubToCents(amount)
            when {
                ym == null -> { (app.querySelector("#formErr") as? HTMLElement)?.textContent = "Месяц в формате ГГГГ-ММ" }
                cents == null -> { (app.querySelector("#formErr") as? HTMLElement)?.textContent = "Некорректная сумма факта" }
                else -> applyForm(ym.toString() to cents)
            }
        })
        val actualDel = app.querySelectorAll("[data-actual-del]")
        for (i in 0 until actualDel.length) {
            val b = actualDel.item(i) as? HTMLElement ?: continue
            val k = b.getAttribute("data-actual-del") ?: continue
            b.addEventListener("click", {
                val id = editingId
                if (id != null) {
                    rows = rows.map { if (it.id == id) it.copy(actuals = it.actuals - k) else it }.toMutableList()
                    save(); render()
                }
            })
        }
    }

    app.querySelector("#exportJson")?.addEventListener("click", { download("moneystat.json", entriesToJson(rows), "application/json") })
    app.querySelector("#exportCsv")?.addEventListener("click", { download("moneystat.csv", entriesToCsv(rows), "text/csv") })

    val fileInput = app.querySelector("#fileInput") as? HTMLInputElement
    app.querySelector("#importJson")?.addEventListener("click", { pendingImportIsCsv = false; fileInput?.click() })
    app.querySelector("#importCsv")?.addEventListener("click", { pendingImportIsCsv = true; fileInput?.click() })

    fileInput?.addEventListener("change", { ev: Event ->
        val input = ev.target as? HTMLInputElement ?: return@addEventListener
        val file = input.files?.item(0) ?: return@addEventListener
        val reader = FileReader()
        reader.onload = {
            val text = reader.result as? String ?: ""
            val parsed = if (pendingImportIsCsv) entriesFromCsv(text) { i -> genId() + i } else entriesFromJson(text)
            val valid = parsed.filter { e -> validate(e).isEmpty() }
            if (valid.isNotEmpty()) { rows = valid.toMutableList(); save(); render() } else window.alert("Не удалось разобрать файл")
            null
        }
        reader.readAsText(file); input.value = ""
    })
}

private var pendingImportIsCsv = false
private sealed class FormResult { class Ok(val entry: Entry) : FormResult(); class Err(val message: String) : FormResult() }

private fun readForm(form: HTMLFormElement, editingId: String?): FormResult {
    fun field(name: String): String = (form.elements.namedItem(name) as? HTMLInputElement)?.value?.trim() ?: ""
    fun selVal(name: String): String = (form.elements.namedItem(name) as? HTMLSelectElement)?.value ?: ""
    fun checked(name: String): Boolean = (form.elements.namedItem(name) as? HTMLInputElement)?.checked ?: false

    val name = field("name")
    val kind = if (selVal("kind") == "EXPENSE") Kind.EXPENSE else Kind.INCOME
    val amountCents = parseRubToCents(field("amount")) ?: return FormResult.Err("Некорректная сумма")
    val periodicity = if (selVal("periodicity") == "ONE_TIME") Periodicity.ONE_TIME else Periodicity.MONTHLY
    val startDate = SimpleDate.parse(field("startDate"))
    val hasPercent = checked("hasPercent")
    val rate = field("rate").replace(',', '.').toDoubleOrNull() ?: 0.0
    val accrual = when (selVal("accrual")) { "DAILY" -> AccrualMode.DAILY; "AT_END" -> AccrualMode.AT_END; else -> AccrualMode.MONTHLY }
    val endDate = SimpleDate.parse(field("endDate"))
    val folder = field("folder").ifBlank { null }
    val existing = editingId?.let { id -> rows.firstOrNull { it.id == id } }
    val existingActuals = existing?.actuals ?: emptyMap()

    return FormResult.Ok(
        Entry(
            id = editingId ?: genId(), kind = kind, name = name, folder = folder, amountCents = amountCents,
            periodicity = periodicity, startDate = startDate, hasPercent = hasPercent,
            annualRatePercent = rate, accrualMode = accrual, endDate = endDate,
            amountMode = AmountMode.PLANNED, actuals = existingActuals,
            order = existing?.order ?: 0
        )
    )
}

// -------------------- экспорт --------------------

private fun download(filename: String, content: String, mime: String) {
    try {
        val blob = Blob(arrayOf(content), BlobPropertyBag(type = mime))
        val url = URL.createObjectURL(blob)
        val a = document.createElement("a") as HTMLAnchorElement
        a.href = url; a.download = filename; document.body?.appendChild(a); a.click(); document.body?.removeChild(a); URL.revokeObjectURL(url)
    } catch (e: Throwable) {}
}

// -------------------- утилиты --------------------

private var idCounter = 0
private fun genId(): String = "r" + Date().getTime().toLong().toString(36) + (idCounter++).toString(36)
private fun num(d: Double): String { val r = kotlin.math.round(d * 100) / 100.0; return r.toString() }
private fun pad(n: Int): String = if (n < 10) "0$n" else n.toString()
private fun escapeHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

// ---------------------------------------------------------------------------
// Сервис
// ---------------------------------------------------------------------------

const val WEB_VERSION = "1.8.3"
const val REPO_URL = "https://github.com/RomanLyavin/MoneyStat"
const val WEB_URL = "https://romanlyavin.github.io/MoneyStat/"
const val SUPPORT_URL = "https://t.tb.ru/pm_short/AOdA22MAdsS"
const val CONTACT_EMAIL = "lyrv@t-inform.ru"
const val BUG_REPORT_ENDPOINT = "https://moneystat-bug-report.trackfix-bug-report.workers.dev"

private fun serviceCardHtml(): String {
    val sb = StringBuilder()
    sb.append("<div class='card'>")
    sb.append("<h2>О программе · Обновления</h2>")
    sb.append("<p class='muted'>MoneyStat ${escapeHtml(WEB_VERSION)} (Web). Учёт финансов, рубли. " +
        "Данные локально в браузере; импорт/экспорт JSON/CSV. Обновления — перезагрузка свежей сборки.</p>")
    sb.append("<div class='toolbar service'>")
    sb.append("<button type='button' class='secondary' id='aboutBtn'>О программе</button>")
    sb.append("<button type='button' class='secondary' id='supportBtn'>Поддержать</button>")
    sb.append("<button type='button' class='secondary' id='bugBtn'>поделиться багом</button>")
    sb.append("<a class='secondary linkbtn' href='$REPO_URL' target='_blank' rel='noopener'>Репозиторий на GitHub</a>")
    sb.append("</div><div id='serviceMsg' class='muted'></div></div>")
    return sb.toString()
}

private fun wireService(app: HTMLElement) {
    app.querySelector("#aboutBtn")?.addEventListener("click", {
        window.alert(
            "MoneyStat $WEB_VERSION (Web)\n\nУчёт финансов: доходы/расходы, периодичность, вклад/проценты, итого + прогноз.\n" +
                "Данные хранятся локально; импорт/экспорт JSON/CSV.\n\n" +
                "Разработчик: Лявин Роман\nПочта: $CONTACT_EMAIL\nПоддержать: $SUPPORT_URL\n$REPO_URL"
        )
    })
    app.querySelector("#supportBtn")?.addEventListener("click", { window.open(SUPPORT_URL, "_blank", "noopener,noreferrer") })
    app.querySelector("#bugBtn")?.addEventListener("click", {
        val title = "поделиться багом: MoneyStat Web $WEB_VERSION"
        val body = buildString {
            appendLine("**Версия**: MoneyStat Web $WEB_VERSION")
            appendLine("**Платформа**: Web (Kotlin/JS)")
            appendLine("**Браузер**: ${window.navigator.userAgent}")
            appendLine(); appendLine("**Опишите проблему**:"); appendLine(); appendLine("**Шаги воспроизведения**:"); appendLine("1. ")
        }
        val url = "$REPO_URL/issues/new?title=" + encodeURIComponent(title) + "&body=" + encodeURIComponent(body)
        window.open(url, "_blank", "noopener,noreferrer")
    })
}

private external fun encodeURIComponent(s: String): String

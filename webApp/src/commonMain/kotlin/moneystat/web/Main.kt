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
private var rows: MutableList<Entry> = mutableListOf()

private fun currentMonth(): YearMonth {
    val d = Date()
    return YearMonth(d.getFullYear(), d.getMonth() + 1)
}

fun main() {
    rows = load().toMutableList()
    render()
}

// -------------------- персистентность --------------------

private fun load(): List<Entry> {
    val raw = try { localStorage.getItem(STORAGE_KEY) } catch (e: Throwable) { null } ?: return emptyList()
    return try { entriesFromJson(raw) } catch (e: Throwable) { emptyList() }
}

private fun save() {
    try { localStorage.setItem(STORAGE_KEY, entriesToJson(rows)) } catch (e: Throwable) { /* ignore */ }
}

// -------------------- рендер --------------------

private fun render() {
    val app = document.getElementById("app") as? HTMLElement ?: return
    val ref = currentMonth()
    val t = totals(rows, ref)
    val forecast = forecastNextMonthCents(rows, ref)
    val nextMonth = ref.plusMonths(1)
    val sched = monthlySchedule(rows, ref, ref.plusMonths(11), ref)

    val html = StringBuilder()
    html.append("<div class='card'>")
    html.append("<h2>Добавить строку</h2>")
    html.append(formHtml())
    html.append("</div>")

    // Итоги
    html.append("<div class='card'>")
    html.append("<h2>Итого</h2>")
    html.append("<div class='totals'>")
    html.append(box("Доходы (сумма)", formatRub(t.incomeBaseCents), "income"))
    html.append(box("Расходы (сумма)", formatRub(t.expenseBaseCents), "expense"))
    html.append(box("Итого по сумме", formatRub(t.baseTotalCents), null))
    html.append(box("+ проценты доходов", formatRub(t.incomeInterestCents), "income"))
    html.append(box("− проценты расходов", formatRub(t.expenseInterestCents), "expense"))
    html.append(box("Итого с процентами", formatRub(t.totalCents), null))
    html.append("</div>")
    html.append("<div class='totals'>")
    html.append(box("Прогноз за месяц: ${nextMonth.year}-${pad(nextMonth.month)}", formatRub(forecast), if (forecast >= 0) "income" else "expense"))
    html.append("</div>")
    html.append("</div>")

    // Таблица
    html.append("<div class='card'>")
    html.append("<h2>Таблица</h2>")
    html.append("<div class='toolbar'>")
    html.append("<button class='secondary' id='exportJson'>Экспорт JSON</button>")
    html.append("<button class='secondary' id='exportCsv'>Экспорт CSV</button>")
    html.append("<button class='secondary' id='importJson'>Импорт JSON</button>")
    html.append("<button class='secondary' id='importCsv'>Импорт CSV</button>")
    html.append("<input id='fileInput' type='file' style='display:none' accept='.json,.csv,application/json,text/csv'>")
    html.append("</div>")
    if (rows.isEmpty()) {
        html.append("<p class='muted'>Пока пусто. Добавьте доход или расход выше.</p>")
    } else {
        html.append("<table><thead><tr>")
        html.append("<th>Тип</th><th>Название</th><th class='num'>Сумма</th><th>Периодичность</th>")
        html.append("<th>Дата</th><th>Проценты</th><th class='num'>Годовых %</th><th>Начисление</th>")
        html.append("<th class='num'>Срок, мес</th><th class='num'>Проценты за срок</th><th></th></tr></thead><tbody>")
        for (r in rows) {
            val interest = accruedInterestCents(r, ref)
            val typeLabel = if (r.kind == Kind.INCOME) "<span class='income'>Доход</span>" else "<span class='expense'>Расход</span>"
            val percLabel = if (r.kind == Kind.INCOME) "вклад" else "проценты"
            val percBadge = if (r.hasPercent) "<span class='badge'>$percLabel</span>" else "<span class='muted'>—</span>"
            val period = when (r.periodicity) {
                Periodicity.MONTHLY -> "ежемесячно"
                Periodicity.ONE_TIME -> "разово"
            }
            val accrual = when (r.accrualMode) {
                AccrualMode.MONTHLY -> "помесячно"
                AccrualMode.DAILY -> "ежедневно"
                AccrualMode.AT_END -> "в конце срока"
            }
            html.append("<tr>")
            html.append("<td>$typeLabel</td>")
            html.append("<td>${escapeHtml(r.name)}</td>")
            html.append("<td class='num'>${formatRub(r.amountCents)}</td>")
            html.append("<td>$period</td>")
            html.append("<td>${r.startDate?.toString() ?: "<span class='muted'>—</span>"}</td>")
            html.append("<td>$percBadge</td>")
            html.append("<td class='num'>${if (r.hasPercent) num(r.annualRatePercent) else "<span class='muted'>—</span>"}</td>")
            html.append("<td>${if (r.hasPercent) accrual else "<span class='muted'>—</span>"}</td>")
            html.append("<td class='num'>${if (r.hasPercent) r.termMonths.toString() else "<span class='muted'>—</span>"}</td>")
            html.append("<td class='num'>${formatRub(interest)}</td>")
            html.append("<td><button class='danger' data-del='${escapeHtml(r.id)}'>Удалить</button></td>")
            html.append("</tr>")
        }
        html.append("</tbody></table>")
    }
    html.append("</div>")

    // Сервис: О программе / Поддержать / поделиться багом
    html.append(serviceCardHtml())

    // Помесячная сетка
    html.append("<div class='card'>")
    html.append("<h2>Движение по месяцам (12 мес.)</h2>")
    html.append("<table><thead><tr><th>Месяц</th><th class='num'>Доходы</th><th class='num'>Расходы</th><th class='num'>Итого</th></tr></thead><tbody>")
    for (m in sched) {
        val cls = if (m.netCents >= 0) "income" else "expense"
        html.append("<tr><td>${m.month.year}-${pad(m.month.month)}</td>")
        html.append("<td class='num income'>${formatRub(m.incomeCents)}</td>")
        html.append("<td class='num expense'>${formatRub(m.expenseCents)}</td>")
        html.append("<td class='num $cls'>${formatRub(m.netCents)}</td></tr>")
    }
    html.append("</tbody></table></div>")

    app.innerHTML = html.toString()
    wireUp(app)
    wireService(app)
}

private fun formHtml(): String = """
<form id='addForm'>
  <label>Тип<select name='kind'><option value='INCOME'>Доход</option><option value='EXPENSE'>Расход</option></select></label>
  <label>Название<input name='name' required placeholder='Например, зарплата'></label>
  <label>Сумма, ₽<input name='amount' required inputmode='decimal' placeholder='0,00'></label>
  <label>Периодичность<select name='periodicity'><option value='MONTHLY'>Ежемесячно</option><option value='ONE_TIME'>Разово</option></select></label>
  <label>Дата начала / дата<input name='startDate' type='date'></label>
  <label class='row'><input type='checkbox' name='hasPercent' id='hasPercent'> Проценты (<span class='muted'>вклад / кредит</span>)</label>
  <label>Годовые %<input name='rate' inputmode='decimal' placeholder='0'></label>
  <label>Начисление<select name='accrual'>
      <option value='MONTHLY'>Помесячно</option><option value='DAILY'>Ежедневно</option><option value='AT_END'>В конце срока</option></select></label>
  <label>Срок, мес<input name='term' inputmode='numeric' placeholder='12'></label>
  <label>Дата начала начисления<input name='percentStart' type='date'></label>
  <div class='row'><button type='submit'>Добавить</button></div>
  <div class='err' id='formErr'></div>
</form>
""".trimIndent()

private fun box(label: String, value: String, cls: String?): String =
    "<div class='box'><div class='label'>${escapeHtml(label)}</div><div class='value ${cls ?: ""}'>${escapeHtml(value)}</div></div>"

// -------------------- события --------------------

private fun wireUp(app: HTMLElement) {
    val form = app.querySelector("#addForm") as? HTMLFormElement
    form?.addEventListener("submit", { ev: Event ->
        ev.preventDefault()
        val err = app.querySelector("#formErr") as? HTMLElement
        val res = readForm(form)
        when (res) {
            is FormResult.Err -> { err?.textContent = res.message }
            is FormResult.Ok -> {
                val problems = validate(res.entry)
                if (problems.isNotEmpty()) {
                    err?.textContent = problems.joinToString("; ")
                } else {
                    rows.add(res.entry)
                    save()
                    render()
                }
            }
        }
    })

    // удаление
    val delButtons = app.querySelectorAll("[data-del]")
    for (i in 0 until delButtons.length) {
        val b = delButtons.item(i) as? HTMLElement ?: continue
        val id = b.getAttribute("data-del") ?: continue
        b.addEventListener("click", {
            rows.removeAll { it.id == id }
            save()
            render()
        })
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
            if (parsed.isNotEmpty()) {
                rows = parsed.toMutableList()
                save()
                render()
            } else {
                window.alert("Не удалось разобрать файл")
            }
            null
        }
        reader.readAsText(file)
        input.value = ""
    })
}

private var pendingImportIsCsv = false

private sealed class FormResult {
    class Ok(val entry: Entry) : FormResult()
    class Err(val message: String) : FormResult()
}

private fun readForm(form: HTMLFormElement): FormResult {
    fun field(name: String): String = (form.elements.namedItem(name) as? HTMLInputElement)?.value?.trim() ?: ""
    fun sel(name: String): String = (form.elements.namedItem(name) as? HTMLSelectElement)?.value ?: ""
    fun checked(name: String): Boolean = (form.elements.namedItem(name) as? HTMLInputElement)?.checked ?: false

    val name = field("name")
    val kind = if (sel("kind") == "EXPENSE") Kind.EXPENSE else Kind.INCOME
    val amountCents = parseRubToCents(field("amount")) ?: return FormResult.Err("Некорректная сумма")
    val periodicity = if (sel("periodicity") == "ONE_TIME") Periodicity.ONE_TIME else Periodicity.MONTHLY
    val startDate = SimpleDate.parse(field("startDate"))
    val hasPercent = checked("hasPercent")
    val rate = field("rate").replace(',', '.').toDoubleOrNull() ?: 0.0
    val accrual = when (sel("accrual")) {
        "DAILY" -> AccrualMode.DAILY
        "AT_END" -> AccrualMode.AT_END
        else -> AccrualMode.MONTHLY
    }
    val term = field("term").toIntOrNull() ?: 0
    val percentStart = SimpleDate.parse(field("percentStart"))

    return FormResult.Ok(
        Entry(
            id = genId(),
            kind = kind,
            name = name,
            amountCents = amountCents,
            periodicity = periodicity,
            startDate = startDate,
            hasPercent = hasPercent,
            annualRatePercent = rate,
            accrualMode = accrual,
            termMonths = term,
            percentStartDate = percentStart
        )
    )
}

// -------------------- экспорт --------------------

private fun download(filename: String, content: String, mime: String) {
    try {
        val blob = Blob(arrayOf(content), BlobPropertyBag(type = mime))
        val url = URL.createObjectURL(blob)
        val a = document.createElement("a") as HTMLAnchorElement
        a.href = url
        a.download = filename
        document.body?.appendChild(a)
        a.click()
        document.body?.removeChild(a)
        URL.revokeObjectURL(url)
    } catch (e: Throwable) { /* ignore */ }
}

// -------------------- утилиты --------------------

private var idCounter = 0
private fun genId(): String = "r" + Date().getTime().toLong().toString(36) + (idCounter++).toString(36)

private fun num(d: Double): String {
    val r = (d * 100).let { kotlin.math.round(it) } / 100.0
    return r.toString()
}

private fun pad(n: Int): String = if (n < 10) "0$n" else n.toString()

private fun escapeHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

// ---------------------------------------------------------------------------
// Сервис: версия, «О программе», «Поддержать», «поделиться багом» (как в Online-Challenges)
// ---------------------------------------------------------------------------

const val WEB_VERSION = "1.0.0"
const val REPO_URL = "https://github.com/RomanLyavin/MoneyStat"
const val SUPPORT_URL = "https://t.tb.ru/pm_short/AOdA22MAdsS"
const val CONTACT_EMAIL = "lyrv@t-inform.ru"
const val BUG_REPORT_ENDPOINT = ""  // заполнить после wrangler deploy; см. worker/bug-report

private fun serviceCardHtml(): String {
    val sb = StringBuilder()
    sb.append("<div class='card'>")
    sb.append("<h2>О программе · Обновления</h2>")
    sb.append("<p class='muted'>MoneyStat ${escapeHtml(WEB_VERSION)} (Web). Учёт финансов, рубли. " +
        "Версии выкладываются на GitHub; веб-версия обновляется перезагрузкой свежей сборки.</p>")
    sb.append("<div class='toolbar'>")
    sb.append("<button class='secondary' id='aboutBtn'>О программе</button>")
    sb.append("<button class='secondary' id='supportBtn'>Поддержать</button>")
    sb.append("<button class='secondary' id='bugBtn'>поделиться багом</button>")
    sb.append("<a class='secondary' href='$REPO_URL' target='_blank' rel='noopener' style='padding:9px 14px;border-radius:6px;background:#e3e6ea;text-decoration:none;color:#1a1a1a'>Репозиторий на GitHub</a>")
    sb.append("</div>")
    sb.append("<div id='serviceMsg' class='muted'></div>")
    sb.append("</div>")
    return sb.toString()
}

private fun wireService(app: HTMLElement) {
    app.querySelector("#aboutBtn")?.addEventListener("click", {
        window.alert(
            "MoneyStat $WEB_VERSION (Web)\n\n" +
                "Учёт финансов: доходы/расходы, периодичность, вклад/проценты, итого + прогноз.\n" +
                "Данные хранятся локально в браузере; импорт/экспорт JSON/CSV.\n\n" +
                "Разработчик: Лявин Роман\nПочта: $CONTACT_EMAIL\nПоддержать: $SUPPORT_URL\n$REPO_URL"
        )
    })
    app.querySelector("#supportBtn")?.addEventListener("click", { window.open(SUPPORT_URL, "_blank") })
    app.querySelector("#bugBtn")?.addEventListener("click", {
        val title = "поделиться багом: " + "MoneyStat Web $WEB_VERSION"
        val body = buildString {
            appendLine("**Версия**: MoneyStat Web $WEB_VERSION")
            appendLine("**Платформа**: Web (Kotlin/JS)")
            appendLine("**Браузер**: ${window.navigator.userAgent}")
            appendLine()
            appendLine("**Опишите проблему**:")
            appendLine()
            appendLine("**Шаги воспроизведения**:")
            appendLine("1. ")
        }
        val url = "$REPO_URL/issues/new?title=" + encodeURIComponent(title) + "&body=" + encodeURIComponent(body)
        window.open(url, "_blank")
    })
}

private external fun encodeURIComponent(s: String): String

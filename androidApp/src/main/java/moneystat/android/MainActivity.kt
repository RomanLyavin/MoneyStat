package moneystat.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import moneystat.android.update.*
import moneystat.core.*
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val ctx = LocalContext.current
            val prefs = remember { ctx.getSharedPreferences("moneystat", Context.MODE_PRIVATE) }
            var dark by remember { mutableStateOf(prefs.getBoolean("dark", false)) }
            var hideCompleted by remember { mutableStateOf(prefs.getBoolean("hideCompleted", true)) }
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface {
                    val vm: MoneyStatViewModel = viewModel()
                    LaunchedEffect(Unit) { vm.init(ctx.filesDir) }
                    MoneyStatScreen(
                        vm = vm,
                        dark = dark,
                        onToggleDark = { dark = it; prefs.edit().putBoolean("dark", it).apply() },
                        hideCompleted = hideCompleted,
                        onToggleHideCompleted = { hideCompleted = it; prefs.edit().putBoolean("hideCompleted", it).apply() }
                    )
                }
            }
        }
    }
}

@Composable
fun MoneyStatScreen(
    vm: MoneyStatViewModel,
    dark: Boolean,
    onToggleDark: (Boolean) -> Unit,
    hideCompleted: Boolean,
    onToggleHideCompleted: (Boolean) -> Unit
) {
    val rows by vm.rows.collectAsState()
    val reference by vm.reference.collectAsState()
    val loaded by vm.loaded.collectAsState()
    val message by vm.message.collectAsState()
    val ctx = LocalContext.current

    var importPreview by remember { mutableStateOf<MoneyStatViewModel.ImportPreview?>(null) }
    var rangeMonths by remember { mutableStateOf(3) }
    var rangeMode by remember { mutableStateOf("future") } // past | today | future
    var rangeShift by remember { mutableStateOf(0) }
    var addExpanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Entry?>(null) }

    LaunchedEffect(message) {
        val text = message
        if (text != null) {
            Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
            vm.consumeMessage()
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        val pending = vm.pendingExport()
        if (uri != null && pending != null) {
            try {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(pending.third.toByteArray(Charsets.UTF_8)) }
                    ?: Toast.makeText(ctx, "Не удалось открыть файл для записи", Toast.LENGTH_LONG).show()
            } catch (e: Throwable) {
                Toast.makeText(ctx, "Ошибка экспорта: ${e.message ?: "не удалось записать файл"}", Toast.LENGTH_LONG).show()
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { readLimited(it, MAX_IMPORT_BYTES) }
                if (bytes == null) {
                    Toast.makeText(ctx, "Не удалось прочитать файл", Toast.LENGTH_LONG).show()
                } else {
                    val text = bytes.toString(Charsets.UTF_8)
                    val preview = vm.prepareImport(text, vm.pendingImportIsCsv)
                    if (preview == null) Toast.makeText(ctx, "Не удалось разобрать файл", Toast.LENGTH_LONG).show()
                    else importPreview = preview
                }
            } catch (e: Throwable) {
                Toast.makeText(ctx, e.message ?: "Ошибка чтения файла", Toast.LENGTH_LONG).show()
            }
        }
    }

    val totals = remember(rows, reference) { vm.currentTotals }
    val forecast = remember(rows, reference) { vm.forecastNextMonth }
    val (scheduleFrom, scheduleTo) = when (rangeMode) {
        "past" -> {
            val end = reference.plusMonths(-1 + rangeShift * rangeMonths)
            end.plusMonths(-(rangeMonths - 1)) to end
        }
        "today" -> reference.plusMonths(rangeShift) to reference.plusMonths(rangeShift)
        else -> {
            val start = reference.plusMonths(rangeShift * rangeMonths)
            start to start.plusMonths(rangeMonths - 1)
        }
    }
    val schedule = remember(rows, reference, rangeMonths, rangeMode, rangeShift) { vm.monthBalances(scheduleFrom, scheduleTo) }

    if (importPreview != null) {
        val preview = importPreview!!
        AlertDialog(
            onDismissRequest = { importPreview = null },
            title = { Text("Импорт данных") },
            text = {
                Text(
                    "Будет импортировано строк: ${preview.rows.size} из ${preview.total}" +
                        (if (preview.rejected > 0) " (отклонено: ${preview.rejected})" else "") +
                        ".\n\nТекущие данные будут заменены."
                )
            },
            confirmButton = {
                Button(onClick = { vm.applyImport(preview); importPreview = null }) { Text("Импортировать") }
            },
            dismissButton = {
                TextButton(onClick = { importPreview = null }) { Text("Отмена") }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("MoneyStat", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("Учёт финансов · рубли", style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("тёмная тема", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                Switch(checked = dark, onCheckedChange = onToggleDark)
            }
        }
        Spacer(Modifier.height(12.dp))

        // (1) Итого за текущий месяц
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Итого за ${reference.year}-${pad2(reference.month)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                MoneyLine("Сумма в начале", formatRub(totals.startBalanceCents))
                MoneyLine("Доходы", formatRub(totals.monthIncomeCents))
                MoneyLine("Расходы", formatRub(totals.monthExpenseCents))
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Сумма в конце: ${formatRub(totals.endBalanceCents)}", fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(12.dp))

        if (!loaded) {
            Text("Загрузка…", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
        }

        // (2) Движение по месяцам
        MonthScheduleCard(
            sched = schedule,
            rangeMonths = rangeMonths,
            rangeMode = rangeMode,
            forecast = forecast,
            nextMonth = reference.plusMonths(1),
            onSelect = { mode, m -> rangeMode = mode; rangeMonths = m; rangeShift = 0 },
            onShiftLeft = { rangeShift -= 1 },
            onShiftRight = { rangeShift += 1 }
        )

        Spacer(Modifier.height(12.dp))

        // (2) Добавить строку (свёрнуто) + редактирование
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                TextButton(onClick = { addExpanded = !addExpanded; if (!addExpanded) editing = null }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (editing != null) "Редактировать строку" else "Добавить строку", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                    Spacer(Modifier.weight(1f))
                    Text(if (addExpanded) "▾" else "▸")
                }
                if (addExpanded) {
                    AddEntryForm(
                        validate = vm::validateRow,
                        existing = editing,
                        onSubmit = { entry ->
                            if (editing != null) vm.update(entry) else vm.add(entry)
                            editing = null; addExpanded = false
                        },
                        onCancel = { editing = null },
                        onDelete = editing?.let { e -> { vm.remove(e.id); editing = null; addExpanded = false } }
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // (4) Детально + экспорт/импорт
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Детально", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = hideCompleted, onCheckedChange = onToggleHideCompleted)
                    Text("Скрыть завершённые", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                val visibleRows = if (hideCompleted) rows.filter { !isCompletedRow(it, reference) } else rows
                val hiddenCount = rows.size - visibleRows.size
                if (rows.isEmpty()) {
                    Text("Пока пусто. Добавьте доход или расход.", style = MaterialTheme.typography.bodySmall)
                } else if (visibleRows.isEmpty()) {
                    Text(
                        "Все строки скрыты фильтром ($hiddenCount). Снимите «Скрыть завершённые», чтобы увидеть.",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    var expandedFolders by remember { mutableStateOf(setOf<String>()) }
                    @Composable
                    fun FolderBlock(g: moneystat.core.EntryGroup, level: Int) {
                        val key = g.path
                        val pad = (level * 12).dp
                        Card(Modifier.fillMaxWidth().padding(start = pad, top = 4.dp, bottom = 4.dp)) {
                            Column(Modifier.padding(12.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(g.name, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f), overflow = TextOverflow.Ellipsis)
                                    Text(formatRub(g.netCents), fontWeight = FontWeight.Bold, maxLines = 1)
                                    TextButton(onClick = {
                                        expandedFolders = if (expandedFolders.contains(key)) expandedFolders - key else expandedFolders + key
                                    }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                                        Text(if (expandedFolders.contains(key)) "▾" else "▸", maxLines = 1)
                                    }
                                }
                                if (expandedFolders.contains(key)) {
                                    g.children.forEach { child -> FolderBlock(child, level + 1) }
                                    g.rows.forEach { r ->
                                        EntryCard(
                                            r = r, interest = monthlyInterestCents(r, reference, reference),
                                            onEdit = { editing = r; addExpanded = true },
                                            onUp = { vm.move(r.id, -1) },
                                            onDown = { vm.move(r.id, 1) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    for (g in groupEntriesByFolder(visibleRows, reference)) {
                        FolderBlock(g, 0)
                    }
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        vm.pendingExportName = "moneystat.json"
                        vm.pendingExportMime = "application/json"
                        vm.pendingExportData = vm.exportJson()
                        exportLauncher.launch("moneystat.json")
                    }, modifier = Modifier.weight(1f)) { Text("Экспорт JSON", maxLines = 1) }
                    Button(onClick = {
                        vm.pendingExportName = "moneystat.csv"
                        vm.pendingExportMime = "text/csv"
                        vm.pendingExportData = vm.exportCsv()
                        exportLauncher.launch("moneystat.csv")
                    }, modifier = Modifier.weight(1f)) { Text("Экспорт CSV", maxLines = 1) }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.pendingImportIsCsv = false; importLauncher.launch(arrayOf("application/json", "*/*")) }, modifier = Modifier.weight(1f)) { Text("Импорт JSON", maxLines = 1) }
                    Button(onClick = { vm.pendingImportIsCsv = true; importLauncher.launch(arrayOf("text/csv", "*/*")) }, modifier = Modifier.weight(1f)) { Text("Импорт CSV", maxLines = 1) }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // (5) О программе и т.д. внизу
        ServiceSection()

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun MonthScheduleCard(
    sched: List<MonthBalance>,
    rangeMonths: Int,
    rangeMode: String,
    forecast: Long,
    nextMonth: YearMonth,
    onSelect: (String, Int) -> Unit,
    onShiftLeft: () -> Unit,
    onShiftRight: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Движение по месяцам", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onShiftLeft, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) { Text("<", maxLines = 1) }
                listOf(12, 6, 3).forEach { n ->
                    FilterChip(selected = rangeMode == "past" && rangeMonths == n, onClick = { onSelect("past", n) }, label = { Text("$n", maxLines = 1) })
                }
                FilterChip(selected = rangeMode == "today", onClick = { onSelect("today", 1) }, label = { Text("Сегодня", maxLines = 1) })
                listOf(3, 6, 12).forEach { n ->
                    FilterChip(selected = rangeMode == "future" && rangeMonths == n, onClick = { onSelect("future", n) }, label = { Text("$n", maxLines = 1) })
                }
                TextButton(onClick = onShiftRight, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) { Text(">", maxLines = 1) }
            }
            Spacer(Modifier.height(4.dp))
            sched.forEach { m ->
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${m.flow.month.year}-${pad2(m.flow.month.month)}", fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(formatRub(m.flow.netCents), fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Text("Доходы: ${formatRub(m.flow.incomeCents)}", maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text("Расходы: ${formatRub(m.flow.expenseCents)}", maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Text("Остаток: ${formatRub(m.endBalanceCents)}", maxLines = 1, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                }
                HorizontalDivider()
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Прогноз на ${nextMonth.year}-${pad2(nextMonth.month)}: ${formatRub(forecast)}",
                fontWeight = FontWeight.Bold,
                color = if (forecast >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
fun MoneyLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

@Composable
fun EntryCard(r: Entry, interest: Long, onEdit: () -> Unit, onUp: () -> Unit, onDown: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text((if (r.kind == Kind.INCOME) "Доход" else "Расход") + " · " + r.name, fontWeight = FontWeight.Bold)
                    Text(
                        (if (r.periodicity == Periodicity.MONTHLY) "ежемесячно" else "разово") + (r.startDate?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(formatRub(signedAmountCents(r)), fontWeight = FontWeight.Bold, maxLines = 1)
            }
            if (r.hasPercent) {
                Spacer(Modifier.height(4.dp))
                Text(
                    (if (r.kind == Kind.INCOME) "вклад" else "проценты") + " · ${r.annualRatePercent}% · " +
                        (r.endDate?.let { "до $it" } ?: "бессрочно") + " · в этом месяце ${formatRub(interest)}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (r.actuals.isNotEmpty()) {
                Text("факт · ${r.actuals.size} мес.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onUp, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("▲", maxLines = 1) }
                TextButton(onClick = onDown, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("▼", maxLines = 1) }
                TextButton(onClick = onEdit, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("Изменить", maxLines = 1) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(label: String, value: SimpleDate?, onChange: (SimpleDate?) -> Unit, hint: String? = null) {
    var show by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value?.toString() ?: "",
            onValueChange = {},
            readOnly = true,
            label = { Text(label, maxLines = 1) },
            placeholder = if (hint != null) { { Text(hint) } } else null,
            trailingIcon = { TextButton(onClick = { show = true }) { Text("Выбрать", maxLines = 1) } },
            modifier = Modifier.fillMaxWidth()
        )
        if (value != null) {
            TextButton(onClick = { onChange(null) }, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)) { Text("Очистить", style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (show) {
        val state = rememberDatePickerState(initialSelectedDateMillis = value?.toEpochDay()?.times(86_400_000L))
        DatePickerDialog(
            onDismissRequest = { show = false },
            confirmButton = {
                TextButton(onClick = {
                    onChange(state.selectedDateMillis?.let { SimpleDate.fromEpochDay(floorDiv(it, 86_400_000L)) })
                    show = false
                }) { Text("ОК") }
            },
            dismissButton = { TextButton(onClick = { show = false }) { Text("Отмена") } }
        ) { DatePicker(state = state) }
    }
}

@Composable
fun AddEntryForm(
    validate: (Entry) -> List<String>,
    existing: Entry? = null,
    onSubmit: (Entry) -> Unit,
    onCancel: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    val formKey = existing?.id ?: "new"
    var kindName by rememberSaveable(formKey) { mutableStateOf(existing?.kind?.name ?: "INCOME") }
    var name by rememberSaveable(formKey) { mutableStateOf(existing?.name ?: "") }
    var folder by rememberSaveable(formKey) { mutableStateOf(existing?.folder ?: "") }
    var amount by rememberSaveable(formKey) { mutableStateOf(existing?.amountCents?.let { centsToRubString(it).replace('.', ',') } ?: "") }
    var periodicityName by rememberSaveable(formKey) { mutableStateOf(existing?.periodicity?.name ?: "MONTHLY") }
    var startEpoch by rememberSaveable(formKey) { mutableStateOf(existing?.startDate?.toEpochDay() ?: Long.MIN_VALUE) }
    var hasPercent by rememberSaveable(formKey) { mutableStateOf(existing?.hasPercent ?: false) }
    var rate by rememberSaveable(formKey) { mutableStateOf(existing?.annualRatePercent?.let { numStr(it) } ?: "") }
    var accrualName by rememberSaveable(formKey) { mutableStateOf(existing?.accrualMode?.name ?: "MONTHLY") }
    var endEpoch by rememberSaveable(formKey) { mutableStateOf(existing?.endDate?.toEpochDay() ?: Long.MIN_VALUE) }
    var actualsCsv by rememberSaveable(formKey) { mutableStateOf(existing?.actuals?.let { actualsToCsv(it) } ?: "") }
    val actuals: Map<String, Long> = remember(actualsCsv) { actualsFromCsv(actualsCsv) }
    val initialActual = existing?.actuals?.entries?.maxByOrNull { it.key }
    var actualMonth by rememberSaveable(formKey) { mutableStateOf(initialActual?.key ?: SimpleDate.today().toString().take(7)) }
    var actualAmount by rememberSaveable(formKey) { mutableStateOf(initialActual?.value?.let { centsToRubString(it) } ?: "") }
    var error by rememberSaveable(formKey) { mutableStateOf("") }
    val startDate = if (startEpoch == Long.MIN_VALUE) null else SimpleDate.fromEpochDay(startEpoch)
    val endDate = if (endEpoch == Long.MIN_VALUE) null else SimpleDate.fromEpochDay(endEpoch)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = kindName == "INCOME", onClick = { kindName = "INCOME" }, label = { Text("Доход", maxLines = 1) })
            FilterChip(selected = kindName == "EXPENSE", onClick = { kindName = "EXPENSE" }, label = { Text("Расход", maxLines = 1) })
        }
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = amount, onValueChange = { amount = it }, label = { Text("Сумма, ₽") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = periodicityName == "MONTHLY", onClick = { periodicityName = "MONTHLY" }, label = { Text("Ежемесячно", maxLines = 1) })
            FilterChip(selected = periodicityName == "ONE_TIME", onClick = { periodicityName = "ONE_TIME" }, label = { Text("Разово", maxLines = 1) })
        }
        DateField(
            label = if (periodicityName == "ONE_TIME") "Дата" else "Дата начала",
            value = startDate,
            onChange = { startEpoch = it?.toEpochDay() ?: Long.MIN_VALUE }
        )

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = hasPercent, onCheckedChange = { hasPercent = it })
            Text(if (kindName == "INCOME") "Вклад (проценты)" else "Проценты (кредит)", maxLines = 1)
        }

        if (hasPercent) {
            OutlinedTextField(value = rate, onValueChange = { rate = it }, label = { Text("%") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = accrualName == "MONTHLY", onClick = { accrualName = "MONTHLY" }, label = { Text("Помесячно", maxLines = 1) })
                FilterChip(selected = accrualName == "DAILY", onClick = { accrualName = "DAILY" }, label = { Text("Ежедневно", maxLines = 1) })
                FilterChip(selected = accrualName == "AT_END", onClick = { accrualName = "AT_END" }, label = { Text("В конце срока", maxLines = 1) })
            }
            DateField(label = "Дата окончания", value = endDate, onChange = { endEpoch = it?.toEpochDay() ?: Long.MIN_VALUE }, hint = "бессрочно")
            if (accrualName == "AT_END") {
                Text("«В конце срока» работает при заданной дате окончания; бессрочный → помесячно.", style = MaterialTheme.typography.bodySmall)
            }
        }

        OutlinedTextField(value = folder, onValueChange = { folder = it }, label = { Text("Папка") }, placeholder = { Text("Например, Доходы/Вера") }, modifier = Modifier.fillMaxWidth())

        // фактическая сумма по месяцу (если указана — используется вместо плана)
        Text("Факт за месяц (необязательно)", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = actualMonth, onValueChange = { actualMonth = it }, label = { Text("Месяц") }, placeholder = { Text("2026-12") }, modifier = Modifier.weight(1f))
            OutlinedTextField(value = actualAmount, onValueChange = { actualAmount = it }, label = { Text("Факт, ₽") }, modifier = Modifier.weight(1f))
        }
        Button(onClick = {
            val ym = YearMonth.parse(actualMonth)
            val cents = parseRubToCents(actualAmount)
            when {
                ym == null -> error = "Месяц в формате ГГГГ-ММ"
                cents == null -> error = "Некорректная сумма факта"
                else -> { actualsCsv = actualsToCsv(actuals + (ym.toString() to cents)); actualMonth = ym.toString(); actualAmount = ""; error = "" }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Записать факт") }
        for ((k, v) in actuals.toSortedMap()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("$k: ${formatRub(v)}", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                TextButton(onClick = { actualsCsv = actualsToCsv(actuals - k) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("×") }
            }
        }
        Text("Если факт указан — берётся он, иначе плановая сумма.", style = MaterialTheme.typography.bodySmall)

        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val kind = if (kindName == "EXPENSE") Kind.EXPENSE else Kind.INCOME
                val amountCents = parseRubToCents(amount)
                if (amountCents == null) { error = "Некорректная сумма" } else {
                    val periodicity = if (periodicityName == "ONE_TIME") Periodicity.ONE_TIME else Periodicity.MONTHLY
                    val accrual = when (accrualName) { "DAILY" -> AccrualMode.DAILY; "AT_END" -> AccrualMode.AT_END; else -> AccrualMode.MONTHLY }
                    val entry = Entry(
                        id = existing?.id ?: "",
                        kind = kind,
                        name = name.trim(),
                        folder = folder.trim().ifBlank { null },
                        amountCents = amountCents,
                        periodicity = periodicity,
                        startDate = startDate,
                        hasPercent = hasPercent,
                        annualRatePercent = rate.replace(',', '.').toDoubleOrNull() ?: 0.0,
                        accrualMode = accrual,
                        endDate = endDate,
                        amountMode = if (actuals.isNotEmpty()) AmountMode.ACTUAL else AmountMode.PLANNED,
                        actuals = actuals,
                        order = existing?.order ?: 0
                    )
                    val problems = validate(entry)
                    if (problems.isNotEmpty()) error = problems.joinToString("; ") else { onSubmit(entry); error = "" }
                }
            }, modifier = Modifier.weight(1f)) { Text(if (existing != null) "Сохранить" else "Добавить") }
            if (onCancel != null) { TextButton(onClick = onCancel) { Text("Отмена") } }
        }
        if (onDelete != null) {
            TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                Text("Удалить строку", color = MaterialTheme.colorScheme.error, maxLines = 1)
            }
        }
    }
}

fun accrualLabel(m: AccrualMode): String = when (m) {
    AccrualMode.MONTHLY -> "помесячно"
    AccrualMode.DAILY -> "ежедневно"
    AccrualMode.AT_END -> "в конце срока"
}

fun pad2(n: Int): String = if (n < 10) "0$n" else n.toString()

private const val MAX_IMPORT_BYTES = 10 * 1024 * 1024

/** Читает не более [limit] байт; при превышении бросает исключение. */
private fun readLimited(input: InputStream, limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val count = input.read(buffer)
        if (count <= 0) break
        total += count
        if (total > limit) throw IllegalArgumentException("Файл слишком большой (максимум 10 МБ)")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

private fun numStr(d: Double): String {
    val r = kotlin.math.round(d * 100.0) / 100.0
    return if (r == r.toLong().toDouble()) r.toLong().toString() else r.toString()
}

// ---------------------------------------------------------------------------
// Сервис: О программе / Поддержать / баг / обновления
// ---------------------------------------------------------------------------

@Composable
fun ServiceSection() {
    val ctx = LocalContext.current
    val updVm: UpdateViewModel = viewModel()

    var showAbout by remember { mutableStateOf(false) }
    var showSupport by remember { mutableStateOf(false) }
    var showBug by remember { mutableStateOf(false) }
    var pendingApk by remember { mutableStateOf<File?>(null) }
    var showInstallPermission by remember { mutableStateOf(false) }

    val updateState by updVm.state.collectAsState()
    val currentVersion = BuildConfig.VERSION_NAME

    fun canInstall(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun tryStartInstall(file: File) {
        if (!canInstall()) { pendingApk = file; showInstallPermission = true; return }
        startApkInstall(ctx, file); updVm.reset()
    }

    val installPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val f = pendingApk
        if (f != null && canInstall()) { startApkInstall(ctx, f); updVm.reset() }
        pendingApk = null
    }

    LaunchedEffect(updateState) { val s = updateState; if (s is UpdateState.Ready) tryStartInstall(s.file) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("О программе · Обновления", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("MoneyStat ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall)
            Text(
                "Веб-версия: ${ctx.getString(R.string.web_url)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { openUrl(ctx, ctx.getString(R.string.web_url)) }
            )
            Button(onClick = { showAbout = true }, modifier = Modifier.fillMaxWidth()) { Text("О программе", maxLines = 1) }
            Button(onClick = { showSupport = true }, modifier = Modifier.fillMaxWidth()) { Text("Поддержать", maxLines = 1) }
            Button(onClick = { showBug = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.bug_report_button), maxLines = 1) }
            Button(onClick = { updVm.check(currentVersion) }, modifier = Modifier.fillMaxWidth()) { Text("Обновить (GitHub)", maxLines = 1) }
        }
    }

    if (showAbout) AboutDialog(
        onDismiss = { showAbout = false },
        onUpdate = { showAbout = false; updVm.check(currentVersion) },
        onEmail = { openUrl(ctx, "mailto:lyrv@t-inform.ru") },
        onGitHub = { openUrl(ctx, ctx.getString(R.string.github_repo_url)) },
        onBugReport = { showBug = true }
    )
    if (showSupport) SupportDialog(onDismiss = { showSupport = false }, onSupport = { openUrl(ctx, ctx.getString(R.string.support_url)) })
    if (showBug) BugReportDialog(mode = "moneystat", onDismiss = { showBug = false })

    UpdateStateDialogs(updateState, updVm::reset, { updVm.download(ctx, it, currentVersion) }, { updVm.retry(currentVersion, ctx) })

    if (showInstallPermission) InstallPermissionDialog(
        onDismiss = { showInstallPermission = false },
        onOpenSettings = {
            showInstallPermission = false
            installPermLauncher.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
        }
    )
}

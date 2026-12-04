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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import moneystat.android.update.*
import moneystat.core.*
import java.io.File
import java.io.BufferedReader

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface {
                    val vm: MoneyStatViewModel = viewModel()
                    val ctx = LocalContext.current
                    LaunchedEffect(Unit) { vm.init(ctx.filesDir) }
                    MoneyStatScreen(vm)
                }
            }
        }
    }
}

@Composable
fun MoneyStatScreen(vm: MoneyStatViewModel) {
    val rows by vm.rows.collectAsState()
    val reference by vm.reference.collectAsState()
    val ctx = LocalContext.current

    var pendingExport by remember { mutableStateOf<Pair<String, String>?>(null) } // mime to content
    var pendingImportCsv by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        val data = pendingExport
        if (uri != null && data != null) {
            try {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(data.second.toByteArray()) }
            } catch (e: Throwable) { /* ignore */ }
        }
        pendingExport = null
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    BufferedReader(ins.reader()).readText()
                } ?: ""
                if (pendingImportCsv) vm.importCsv(text) else vm.importJson(text)
            } catch (e: Throwable) { /* ignore */ }
        }
    }

    val totals = vm.currentTotals
    val forecast = vm.forecastNextMonth
    val next = reference.plusMonths(1)

    Column(modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("MoneyStat", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Учёт финансов · рубли", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))

        AddEntryForm(vm = vm, validate = vm::validateRow, onAdd = vm::add)

        Spacer(Modifier.height(12.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Итого", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                MoneyLine("Доходы (сумма)", formatRub(totals.incomeBaseCents))
                MoneyLine("Расходы (сумма)", formatRub(totals.expenseBaseCents))
                MoneyLine("Итого по сумме", formatRub(totals.baseTotalCents))
                MoneyLine("+ проценты доходов", formatRub(totals.incomeInterestCents))
                MoneyLine("− проценты расходов", formatRub(totals.expenseInterestCents))
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(
                    "Итого с процентами: ${formatRub(totals.totalCents)}",
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Прогноз за месяц ${next.year}-${pad2(next.month)}: ${formatRub(forecast)}",
                    color = if (forecast >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Импорт / экспорт", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { pendingExport = "application/json" to vm.exportJson(); exportLauncher.launch("moneystat.json") }) { Text("Экспорт JSON") }
                    Button(onClick = { pendingExport = "text/csv" to vm.exportCsv(); exportLauncher.launch("moneystat.csv") }) { Text("Экспорт CSV") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { pendingImportCsv = false; importLauncher.launch(arrayOf("application/json", "*/*")) }) { Text("Импорт JSON") }
                    Button(onClick = { pendingImportCsv = true; importLauncher.launch(arrayOf("text/csv", "*/*")) }) { Text("Импорт CSV") }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        ServiceSection()

        Spacer(Modifier.height(12.dp))
        Text("Таблица", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        if (rows.isEmpty()) {
            Text("Пока пусто. Добавьте доход или расход.", style = MaterialTheme.typography.bodySmall)
        } else {
            rows.forEach { r -> EntryCard(r = r, interest = vm.interestFor(r), onDelete = { vm.remove(r.id) }) }
        }

        Spacer(Modifier.height(12.dp))
        Text("Движение по месяцам (12 мес.)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        vm.schedule12().forEach { m ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${m.month.year}-${pad2(m.month.month)}")
                Text("+${formatRub(m.incomeCents)}", color = MaterialTheme.colorScheme.primary)
                Text("−${formatRub(m.expenseCents)}", color = MaterialTheme.colorScheme.error)
                Text(formatRub(m.netCents), fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun MoneyLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun EntryCard(r: Entry, interest: Long, onDelete: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(
                        (if (r.kind == Kind.INCOME) "Доход" else "Расход") + " · " + r.name,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        (if (r.periodicity == Periodicity.MONTHLY) "ежемесячно" else "разово") +
                            (r.startDate?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                    Text(formatRub(r.amountCents), fontWeight = FontWeight.Bold)
                    Button(onClick = onDelete) { Text("Удалить") }
                }
            }
            if (r.hasPercent) {
                Spacer(Modifier.height(4.dp))
                Text(
                    (if (r.kind == Kind.INCOME) "вклад" else "проценты") +
                        " · годовых ${r.annualRatePercent}% · " + accrualLabel(r.accrualMode) +
                        " · срок ${r.termMonths} мес · начислено ${formatRub(interest)}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEntryForm(vm: MoneyStatViewModel, validate: (Entry) -> List<String>, onAdd: (Entry) -> Unit) {
    var kindName by remember { mutableStateOf("INCOME") }
    var name by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var periodicityName by remember { mutableStateOf("MONTHLY") }
    var startDate by remember { mutableStateOf("") }
    var hasPercent by remember { mutableStateOf(false) }
    var rate by remember { mutableStateOf("") }
    var accrualName by remember { mutableStateOf("MONTHLY") }
    var term by remember { mutableStateOf("") }
    var percentStart by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Добавить строку", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = kindName == "INCOME", onClick = { kindName = "INCOME" }, label = { Text("Доход") })
                FilterChip(selected = kindName == "EXPENSE", onClick = { kindName = "EXPENSE" }, label = { Text("Расход") })
            }

            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = amount, onValueChange = { amount = it }, label = { Text("Сумма, ₽") }, modifier = Modifier.fillMaxWidth())

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = periodicityName == "MONTHLY", onClick = { periodicityName = "MONTHLY" }, label = { Text("Ежемесячно") })
                FilterChip(selected = periodicityName == "ONE_TIME", onClick = { periodicityName = "ONE_TIME" }, label = { Text("Разово") })
            }
            OutlinedTextField(
                value = startDate, onValueChange = { startDate = it },
                label = { Text(if (periodicityName == "ONE_TIME") "Дата (ГГГГ-ММ-ДД)" else "Дата начала (необяз.)") },
                modifier = Modifier.fillMaxWidth()
            )

            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = hasPercent, onCheckedChange = { hasPercent = it })
                Text(if (kindName == "INCOME") "Вклад (проценты)" else "Проценты (кредит)")
            }

            if (hasPercent) {
                OutlinedTextField(value = rate, onValueChange = { rate = it }, label = { Text("Годовые %") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = accrualName == "MONTHLY", onClick = { accrualName = "MONTHLY" }, label = { Text("Помесячно") })
                    FilterChip(selected = accrualName == "DAILY", onClick = { accrualName = "DAILY" }, label = { Text("Ежедневно") })
                    FilterChip(selected = accrualName == "AT_END", onClick = { accrualName = "AT_END" }, label = { Text("В конце срока") })
                }
                OutlinedTextField(value = term, onValueChange = { term = it }, label = { Text("Срок, мес") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = percentStart, onValueChange = { percentStart = it }, label = { Text("Дата начала начисления (необяз.)") }, modifier = Modifier.fillMaxWidth())
            }

            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

            Button(onClick = {
                val kind = if (kindName == "EXPENSE") Kind.EXPENSE else Kind.INCOME
                val amountCents = parseRubToCents(amount)
                if (amountCents == null) {
                    error = "Некорректная сумма"
                } else {
                    val periodicity = if (periodicityName == "ONE_TIME") Periodicity.ONE_TIME else Periodicity.MONTHLY
                    val accrual = when (accrualName) {
                        "DAILY" -> AccrualMode.DAILY
                        "AT_END" -> AccrualMode.AT_END
                        else -> AccrualMode.MONTHLY
                    }
                    val entry = Entry(
                        id = "",
                        kind = kind,
                        name = name.trim(),
                        amountCents = amountCents,
                        periodicity = periodicity,
                        startDate = SimpleDate.parse(startDate.trim()),
                        hasPercent = hasPercent,
                        annualRatePercent = rate.replace(',', '.').toDoubleOrNull() ?: 0.0,
                        accrualMode = accrual,
                        termMonths = term.toIntOrNull() ?: 0,
                        percentStartDate = SimpleDate.parse(percentStart.trim())
                    )
                    val problems = validate(entry)
                    if (problems.isNotEmpty()) {
                        error = problems.joinToString("; ")
                    } else {
                        onAdd(entry)
                        name = ""; amount = ""; startDate = ""; hasPercent = false; rate = ""; term = ""; percentStart = ""; error = ""
                    }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Добавить") }
        }
    }
}

fun accrualLabel(m: AccrualMode): String = when (m) {
    AccrualMode.MONTHLY -> "помесячно"
    AccrualMode.DAILY -> "ежедневно"
    AccrualMode.AT_END -> "в конце срока"
}

fun pad2(n: Int): String = if (n < 10) "0$n" else n.toString()

// ---------------------------------------------------------------------------
// «О программе» / «Поддержать» / «поделиться багом» / Обновления (как в Online-Challenges)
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

    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun tryStartInstall(file: File) {
        if (!canInstall()) {
            pendingApk = file
            showInstallPermission = true
            return
        }
        startApkInstall(ctx, file)
        updVm.reset()
    }

    val installPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val f = pendingApk
        if (f != null && canInstall()) {
            startApkInstall(ctx, f)
            updVm.reset()
        }
        pendingApk = null
    }

    // когда APK скачан и подпись совпала — предложить установку
    LaunchedEffect(updateState) {
        val s = updateState
        if (s is UpdateState.Ready) {
            tryStartInstall(s.file)
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("О программе · Обновления", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                "MoneyStat ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showAbout = true }) { Text("О программе") }
                Button(onClick = { showSupport = true }) { Text("Поддержать") }
                Button(onClick = { showBug = true }) { Text(stringResource(R.string.bug_report_button)) }
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { updVm.check(currentVersion) }, modifier = Modifier.fillMaxWidth()) { Text("Обновить (GitHub)") }
        }
    }

    if (showAbout) {
        AboutDialog(
            onDismiss = { showAbout = false },
            onUpdate = { showAbout = false; updVm.check(currentVersion) },
            onEmail = { openUrl(ctx, "mailto:lyrv@t-inform.ru") },
            onGitHub = { openUrl(ctx, ctx.getString(R.string.github_repo_url)) },
            onBugReport = { showBug = true }
        )
    }

    if (showSupport) {
        SupportDialog(
            onDismiss = { showSupport = false },
            onSupport = { openUrl(ctx, ctx.getString(R.string.support_url)) }
        )
    }

    if (showBug) {
        BugReportDialog(mode = "moneystat", onDismiss = { showBug = false })
    }

    UpdateStateDialogs(
        state = updateState,
        onDismiss = updVm::reset,
        onDownload = { updVm.download(ctx, it, currentVersion) },
        onRetry = { updVm.retry(currentVersion, ctx) }
    )

    if (showInstallPermission) {
        InstallPermissionDialog(
            onDismiss = { showInstallPermission = false },
            onOpenSettings = {
                showInstallPermission = false
                installPermLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                )
            }
        )
    }
}



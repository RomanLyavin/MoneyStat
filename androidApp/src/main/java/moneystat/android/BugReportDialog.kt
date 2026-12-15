package moneystat.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moneystat.android.BuildConfig
import moneystat.android.R
import moneystat.android.bugreport.BugReportClient
import moneystat.android.bugreport.BugReportException
import moneystat.android.bugreport.BugReportFile
import moneystat.android.bugreport.BugReportMeta
import moneystat.android.bugreport.BugReportValidationError
import moneystat.android.openUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private val BUG_REPORT_MIME_TYPES = arrayOf(
    "image/png",
    "image/jpeg",
    "image/webp",
    "text/plain",
    "application/json",
    "application/octet-stream"
)

private fun displayName(context: Context, uri: Uri): String {
    val cursor = context.contentResolver.query(uri, null, null, null, null)?.use { value ->
        val index = value.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && value.moveToFirst()) value.getString(index) else null
    }
    return cursor ?: uri.lastPathSegment ?: "attachment"
}

private fun readBounded(context: Context, uri: Uri, limit: Int): BugReportFile {
    val name = displayName(context, uri)
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    var total = 0
    val stream = context.contentResolver.openInputStream(uri)
        ?: throw BugReportException("Не удалось прочитать файл")
    stream.use { input ->
        while (total < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - total))
            if (count <= 0) break
            output.write(buffer, 0, count)
            total += count
        }
    }
    return BugReportFile(name, output.toByteArray())
}

@Composable
fun BugReportDialog(
    mode: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<BugReportFile>>(emptyList()) }
    var comment by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var issueUrl by remember { mutableStateOf("") }

    val endpoint = stringResource(R.string.bug_report_endpoint)
    val title = stringResource(R.string.bug_report_button)
    val hint = stringResource(R.string.bug_report_hint)
    val filesLabel = stringResource(R.string.bug_report_files)
    val choose = stringResource(R.string.bug_report_choose)
    val commentLabel = stringResource(R.string.bug_report_comment)
    val emailLabel = stringResource(R.string.bug_report_email)
    val selected = stringResource(R.string.bug_report_selected)
    val publicNotice = stringResource(R.string.bug_report_public_notice)
    val attachmentHint = stringResource(R.string.bug_report_attachment_hint)
    val openIssue = stringResource(R.string.bug_report_open_issue)
    val sendLabel = stringResource(R.string.bug_report_send)
    val close = stringResource(R.string.bug_report_close)
    val sending = stringResource(R.string.bug_report_sending)
    val success = stringResource(R.string.bug_report_success)
    val needFiles = stringResource(R.string.bug_report_need_files)
    val needComment = stringResource(R.string.bug_report_need_comment)
    val tooLarge = stringResource(R.string.bug_report_too_large)
    val wrongExtension = stringResource(R.string.bug_report_wrong_extension)
    val invalidEmail = stringResource(R.string.bug_report_invalid_email)
    val tooManyFiles = stringResource(R.string.bug_report_too_many_files)
    val commentTooLong = stringResource(R.string.bug_report_comment_too_long)
    val errorMessage = stringResource(R.string.bug_report_error)

    fun validationMessage(error: BugReportValidationError): String = when (error) {
        BugReportValidationError.NO_FILES -> needFiles
        BugReportValidationError.BAD_EXTENSION -> wrongExtension
        BugReportValidationError.TOO_LARGE -> tooLarge
        BugReportValidationError.TOO_MANY_FILES -> tooManyFiles
        BugReportValidationError.COMMENT_TOO_LONG -> commentTooLong
        BugReportValidationError.NO_COMMENT -> needComment
        BugReportValidationError.BAD_EMAIL -> invalidEmail
    }

    fun report(text: String, error: Boolean = false) {
        status = text
        isError = error
    }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                var remaining = BugReportClient.MAX_TOTAL_BYTES + 1
                val result = mutableListOf<BugReportFile>()
                for (uri in uris) {
                    val file = readBounded(context, uri, remaining)
                    result += file
                    remaining -= file.bytes.size
                    if (remaining <= 0) break
                }
                result.toList()
            }
            files = loaded
            issueUrl = ""
            report("")
        }
    }

    fun send() {
        if (busy) return
        val error = BugReportClient.validate(files, comment, email)
        if (error != null) {
            report(validationMessage(error), true)
            return
        }
        busy = true
        report(sending)
        scope.launch {
            try {
                val meta = BugReportMeta(
                    client = "android",
                    version = BuildConfig.VERSION_NAME,
                    mode = mode,
                    settings = mapOf("versionCode" to BuildConfig.VERSION_CODE)
                )
                val result = withContext(Dispatchers.IO) {
                    BugReportClient.submit(endpoint, files, comment, email, meta)
                }
                issueUrl = result.issueUrl
                report(success)
            } catch (failure: Exception) {
                // Не показываем пользователю сырые ответы сервера/сети.
                report(errorMessage, true)
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    publicNotice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.height(12.dp))
                Text(filesLabel, style = MaterialTheme.typography.titleSmall)
                Text(
                    attachmentHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { pickFiles.launch(BUG_REPORT_MIME_TYPES) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(choose) }
                if (files.isNotEmpty()) {
                    Text(
                        "$selected: ${files.size}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    files.forEach { file -> Text(file.name, style = MaterialTheme.typography.bodySmall) }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it },
                    label = { Text(commentLabel) },
                    minLines = 4,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(emailLabel) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                if (status.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (issueUrl.isNotBlank()) {
                    TextButton(onClick = { openUrl(context, issueUrl) }) { Text(openIssue) }
                }
            }
        },
        confirmButton = {
            Button(onClick = { send() }, enabled = !busy) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.height(18.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(sendLabel)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(close) }
        }
    )
}

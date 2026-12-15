package moneystat.android.bugreport

import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import org.json.JSONObject

@Suppress("ArrayInDataClass")
data class BugReportFile(val name: String, val bytes: ByteArray)

data class BugReportMeta(
    val client: String,
    val version: String,
    val mode: String,
    val settings: Map<String, Any?> = emptyMap()
)

data class BugReportResult(val issueUrl: String, val issueNumber: Int)

enum class BugReportValidationError {
    NO_FILES,
    BAD_EXTENSION,
    TOO_LARGE,
    TOO_MANY_FILES,
    COMMENT_TOO_LONG,
    NO_COMMENT,
    BAD_EMAIL
}

class BugReportException(message: String) : Exception(message)

object BugReportClient {
    const val MAX_TOTAL_BYTES = 10 * 1024 * 1024
    const val MAX_FILES = 10
    const val MAX_COMMENT_CHARS = 20_000
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private val allowedExtensions = setOf("png", "jpg", "jpeg", "webp", "txt", "log", "json")
    private val emailPattern = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

    fun validate(files: List<BugReportFile>, comment: String, email: String): BugReportValidationError? {
        if (files.isEmpty()) return BugReportValidationError.NO_FILES
        if (files.size > MAX_FILES) return BugReportValidationError.TOO_MANY_FILES
        if (files.any { extensionOf(it.name) !in allowedExtensions }) {
            return BugReportValidationError.BAD_EXTENSION
        }
        if (files.sumOf { it.bytes.size.toLong() } > MAX_TOTAL_BYTES) {
            return BugReportValidationError.TOO_LARGE
        }
        if (comment.length > MAX_COMMENT_CHARS) return BugReportValidationError.COMMENT_TOO_LONG
        if (comment.isBlank()) return BugReportValidationError.NO_COMMENT
        if (!emailPattern.matches(email.trim())) return BugReportValidationError.BAD_EMAIL
        return null
    }

    private fun extensionOf(name: String): String {
        val index = name.lastIndexOf('.')
        return if (index < 0) "" else name.substring(index + 1).lowercase()
    }

    private fun safeName(name: String): String = name
        .replace("\\", "_")
        .replace("\"", "_")
        .replace("\r", "_")
        .replace("\n", "_")

    private fun textPart(boundary: String, name: String, value: String): ByteArray =
        buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n")
            append("\r\n")
            append(value)
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)

    private fun fileHeader(boundary: String, fileName: String): ByteArray = buildString {
        append("--").append(boundary).append("\r\n")
        append("Content-Disposition: form-data; name=\"files\"; filename=\"")
            .append(safeName(fileName)).append("\"\r\n")
        append("Content-Type: application/octet-stream\r\n\r\n")
    }.toByteArray(Charsets.UTF_8)

    internal fun parseResponse(text: String): BugReportResult {
        val json = JSONObject(text)
        val url = json.optString("issueUrl")
        if (url.isBlank()) throw BugReportException("Response has no issue URL")
        return BugReportResult(url, json.optInt("issueNumber"))
    }

    /**
     * Отправляет multipart-форму потоково (без сборки всего тела в памяти).
     * Длина известна заранее, поэтому используется fixed-length streaming.
     */
    fun submit(
        endpoint: String,
        files: List<BugReportFile>,
        comment: String,
        email: String,
        meta: BugReportMeta
    ): BugReportResult {
        val error = validate(files, comment, email)
        if (error != null) throw BugReportException(error.name)
        require(endpoint.startsWith("https://")) { "Bug-report endpoint must use HTTPS" }

        val boundary = "----MoneyStatBugReport${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val settings = JSONObject()
        meta.settings.forEach { (key, value) -> settings.put(key, value ?: JSONObject.NULL) }
        val textParts = listOf(
            textPart(boundary, "comment", comment.trim()),
            textPart(boundary, "email", email.trim()),
            textPart(boundary, "client", meta.client),
            textPart(boundary, "version", meta.version),
            textPart(boundary, "mode", meta.mode),
            textPart(boundary, "settings", settings.toString())
        )
        val fileHeaders = files.map { fileHeader(boundary, it.name) }
        val closing = "--$boundary--\r\n".toByteArray(Charsets.UTF_8)

        var totalLength = 0L
        textParts.forEach { totalLength += it.size }
        for (i in files.indices) {
            totalLength += fileHeaders[i].size
            totalLength += files[i].bytes.size
            totalLength += 2 // \r\n
        }
        totalLength += closing.size

        val connection = URL(endpoint).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(totalLength)
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "MoneyStat/${meta.version}")

        try {
            connection.outputStream.use { output: OutputStream ->
                textParts.forEach { output.write(it) }
                for (i in files.indices) {
                    output.write(fileHeaders[i])
                    output.write(files[i].bytes)
                    output.write(CRLF)
                }
                output.write(closing)
                output.flush()
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (status !in 200..299) throw BugReportException("HTTP $status")
            return parseResponse(text)
        } finally {
            connection.disconnect()
        }
    }

    private val CRLF = byteArrayOf(13, 10)
}

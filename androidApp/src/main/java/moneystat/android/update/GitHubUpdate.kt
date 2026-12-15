package moneystat.android.update

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The latest stable GitHub release with an Android APK asset.
 * [apkUrl] is the GitHub asset API URL, or null when the release has no
 * `.apk` attachment. [sha256Url] points to the published `.sha256` checksum.
 */
data class GitHubRelease(
    val tag: String,
    val version: String,
    val apkUrl: String?,
    val apkName: String?,
    val apkSize: Long,
    val sha256Url: String? = null
)

/**
 * Reads the latest release from the public MoneyStat GitHub repository and
 * downloads its APK. No token is needed: the repository is public, so the app
 * never stores a GitHub token for update checks.
 */
object GitHubUpdate {
    const val REPO_URL = "https://github.com/RomanLyavin/MoneyStat"
    const val API_URL =
        "https://api.github.com/repos/RomanLyavin/MoneyStat/releases/latest"

    private const val MAX_APK_BYTES = 80L * 1024L * 1024L
    private const val MAX_JSON_BYTES = 512 * 1024
    private const val MAX_CHECKSUM_BYTES = 4 * 1024
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    fun parseLatestRelease(json: String): GitHubRelease? {
        val root = JSONObject(json)
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
            return null
        }
        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val version = normalizeTag(tag)
        val assets = root.optJSONArray("assets")
            ?: return GitHubRelease(tag, version, null, null, 0L)

        var best: JSONObject? = null
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            if (best == null) {
                best = asset
                continue
            }
            val bestName = best.optString("name")
            val exact = name.contains(version, ignoreCase = true)
            val bestExact = bestName.contains(version, ignoreCase = true)
            if (exact && !bestExact) best = asset
        }

        val apk = best ?: return GitHubRelease(tag, version, null, null, 0L)
        val apkName = apk.optString("name").takeIf { it.isNotBlank() }
        val apiUrl = apk.optString("url").takeIf { it.isNotBlank() }
        val browserUrl = apk.optString("browser_download_url").takeIf { it.isNotBlank() }

        // Ищем контрольную сумму: <apk>.sha256, иначе любой *.apk.sha256 (предпочтительно с версией).
        var checksumAsset: JSONObject? = null
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".sha256", ignoreCase = true)) continue
            if (apkName != null && name == "$apkName.sha256") {
                checksumAsset = asset
                break
            }
            if (name.contains(".apk", ignoreCase = true)) {
                if (checksumAsset == null) checksumAsset = asset
                else if (name.contains(version, ignoreCase = true)) checksumAsset = asset
            }
        }
        val checksumUrl = checksumAsset?.let { asset ->
            asset.optString("url").takeIf { it.isNotBlank() }
                ?: asset.optString("browser_download_url").takeIf { it.isNotBlank() }
        }

        return GitHubRelease(
            tag = tag,
            version = version,
            apkUrl = apiUrl ?: browserUrl,
            apkName = apkName,
            apkSize = apk.optLong("size", 0L).coerceAtLeast(0L),
            sha256Url = checksumUrl
        )
    }

    /** Converts `v1.0.1` or `1.0.1-beta` to `1.0.1`. */
    fun normalizeTag(tag: String): String =
        tag.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')

    fun isNewer(remote: String, current: String): Boolean =
        compareVersions(remote, current) > 0

    /**
     * Compares numeric version parts. A missing part is treated as zero, so
     * `1.0` and `1.0.0` are equal. Invalid versions compare as equal.
     */
    fun compareVersions(first: String, second: String): Int {
        val left = numericParts(first) ?: return 0
        val right = numericParts(second) ?: return 0
        val size = maxOf(left.size, right.size)
        for (index in 0 until size) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    fun fetchLatest(currentVersion: String): GitHubRelease {
        val connection = openConnection(
            API_URL,
            currentVersion,
            "application/vnd.github+json"
        )
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("GitHub HTTP $code")
            }
            val json = connection.inputStream.use { readLimitedToString(it, MAX_JSON_BYTES) }
            return parseLatestRelease(json)
                ?: throw IOException("GitHub release has no version")
        } finally {
            connection.disconnect()
        }
    }

    /** Скачивает текст контрольной суммы (формат `sha256sum`: "<hex>  <file>"). */
    fun fetchChecksum(url: String, currentVersion: String): String {
        if (!url.startsWith("https://", ignoreCase = true)) {
            throw IOException("Checksum URL must use HTTPS")
        }
        val connection = openConnection(url, currentVersion, "application/octet-stream")
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("Checksum HTTP $code")
            val text = connection.inputStream.use { readLimitedToString(it, MAX_CHECKSUM_BYTES) }
            return parseChecksum(text) ?: throw IOException("Invalid checksum format")
        } finally {
            connection.disconnect()
        }
    }

    /** Возвращает первый 64-символьный hex-токен из файла контрольной суммы. */
    fun parseChecksum(text: String): String? {
        val token = text.trim().split(Regex("\\s+")).firstOrNull() ?: return null
        if (token.length != 64 || token.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        return token.lowercase()
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun downloadApk(
        url: String,
        target: File,
        expectedSize: Long,
        currentVersion: String,
        onProgress: (Int) -> Unit
    ): File {
        if (!url.startsWith("https://", ignoreCase = true)) {
            throw IOException("APK URL must use HTTPS")
        }
        val connection = openConnection(
            url,
            currentVersion,
            "application/octet-stream"
        )
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("APK HTTP $code")
            }
            val total = connection.contentLengthLong.takeIf { it > 0L }
                ?: expectedSize
            if (total > MAX_APK_BYTES) throw IOException("APK is too large")

            target.parentFile?.mkdirs()
            var downloaded = 0L
            connection.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            throw IOException("APK is too large")
                        }
                        output.write(buffer, 0, read)
                        if (total > 0L) {
                            val percent = ((downloaded * 100L) / total)
                                .toInt()
                                .coerceIn(0, 100)
                            onProgress(percent)
                        }
                    }
                }
            }
            if (downloaded <= 0L) throw IOException("Downloaded APK is empty")
            if (expectedSize > 0L && downloaded != expectedSize) {
                throw IOException("Downloaded APK size mismatch")
            }
            return target
        } catch (error: Exception) {
            target.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimitedToString(input: InputStream, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IOException("Response is too large")
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun numericParts(version: String): List<Int>? {
        val cleaned = normalizeTag(version)
        if (cleaned.isEmpty()) return null
        val parts = cleaned.split('.')
        val result = ArrayList<Int>(parts.size)
        for (part in parts) {
            val digits = part.takeWhile { it.isDigit() }
            if (digits.isEmpty()) return null
            result.add(digits.toIntOrNull() ?: return null)
        }
        return result
    }

    private fun openConnection(
        url: String,
        currentVersion: String,
        accept: String
    ): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("Accept", accept)
        connection.setRequestProperty("User-Agent", "MoneyStat/$currentVersion")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        return connection
    }
}

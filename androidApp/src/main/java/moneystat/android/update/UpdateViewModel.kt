package moneystat.android.update

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class UpdateViewModel : ViewModel() {

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private var lastRetry: UpdateState.Retry = UpdateState.Retry.Check

    fun reset() { _state.value = UpdateState.Idle }

    /** Проверить последний релиз на GitHub. */
    fun check(currentVersion: String) {
        lastRetry = UpdateState.Retry.Check
        _state.value = UpdateState.Checking
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { GitHubUpdate.fetchLatest(currentVersion) }
                _state.value = if (GitHubUpdate.isNewer(release.version, currentVersion)) {
                    UpdateState.Available(release)
                } else {
                    UpdateState.UpToDate(currentVersion)
                }
            } catch (e: Exception) {
                _state.value = UpdateState.Error(
                    title = "Не удалось проверить обновления",
                    message = e.message ?: "нет сети или GitHub недоступен",
                    retry = UpdateState.Retry.Check
                )
            }
        }
    }

    /** Скачать APK, сверить подпись и подготовить к установке. */
    fun download(context: Context, release: GitHubRelease, currentVersion: String) {
        val apkUrl = release.apkUrl
        if (apkUrl == null) {
            _state.value = UpdateState.Error(
                title = "Нет APK",
                message = "В релизе нет .apk файла для скачивания.",
                retry = UpdateState.Retry.Check
            )
            return
        }
        val checksumUrl = release.sha256Url
        if (checksumUrl == null) {
            _state.value = UpdateState.Error(
                title = "Нет контрольной суммы",
                message = "В релизе нет файла .sha256 для проверки APK. Обновление отклонено.",
                retry = UpdateState.Retry.Check
            )
            return
        }
        lastRetry = UpdateState.Retry.Download(release)
        _state.value = UpdateState.Downloading(release.version, 0)
        val appContext = context.applicationContext
        viewModelScope.launch {
            try {
                val target = File(File(appContext.cacheDir, "updates").apply { mkdirs() }, "moneystat-${release.version}.apk")
                val file = withContext(Dispatchers.IO) {
                    GitHubUpdate.downloadApk(apkUrl, target, release.apkSize, currentVersion) { percent ->
                        _state.value = UpdateState.Downloading(release.version, percent)
                    }
                }
                val checksumOk = withContext(Dispatchers.IO) {
                    val expected = GitHubUpdate.fetchChecksum(checksumUrl, currentVersion)
                    val actual = GitHubUpdate.sha256(file)
                    expected == actual
                }
                if (!checksumOk) {
                    file.delete()
                    _state.value = UpdateState.Error(
                        title = "Контрольная сумма не совпадает",
                        message = "Скачанный APK повреждён или подменён. Обновление отклонено.",
                        retry = UpdateState.Retry.Download(release)
                    )
                    return@launch
                }
                // сверка подписи и versionCode до установки
                if (!ApkVerifier.isSameApp(appContext, file)) {
                    file.delete()
                    _state.value = UpdateState.Error(
                        title = "Подпись не совпадает",
                        message = "Скачанный APK подписан не тем же ключом. Обновление отклонено.",
                        retry = UpdateState.Retry.Download(release)
                    )
                    return@launch
                }
                val newCode = ApkVerifier.versionCode(appContext, file)
                val installedCode = ApkVerifier.installedVersionCode(appContext)
                if (newCode == null || installedCode == null || newCode <= installedCode) {
                    file.delete()
                    _state.value = UpdateState.Error(
                        title = "Недопустимая версия",
                        message = "Версия скачанного APK не новее установленной. Обновление отклонено.",
                        retry = UpdateState.Retry.Check
                    )
                    return@launch
                }
                _state.value = UpdateState.Ready(release, file)
            } catch (e: Exception) {
                _state.value = UpdateState.Error(
                    title = "Ошибка загрузки",
                    message = e.message ?: "не удалось скачать APK",
                    retry = UpdateState.Retry.Download(release)
                )
            }
        }
    }

    fun retry(currentVersion: String, context: Context) {
        when (val r = lastRetry) {
            UpdateState.Retry.Check -> check(currentVersion)
            is UpdateState.Retry.Download -> download(context, r.release, currentVersion)
        }
    }
}

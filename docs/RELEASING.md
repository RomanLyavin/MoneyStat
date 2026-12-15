# Релизы, GitHub, обновления, баг-репорты

## Версии

Единый источник версии (не хардкодить в UI):

- **Android**: `androidApp/build.gradle.kts` → `versionCode` (растёт на каждый релиз, целое), `versionName` (semver, напр. `1.0.0`). Экраны берут `BuildConfig.VERSION_NAME` / `BuildConfig.VERSION_CODE`.
- **Web**: `webApp/.../Main.kt` → `WEB_VERSION`.
- Git-тег: `vX.Y.Z` == `versionName`/`WEB_VERSION`.

## Готовый APK (для телефона)

```powershell
$root='E:\Ai\OpenCode\MoneyStat'; $env:JAVA_HOME="$root\.tools\jdk"; $env:GRADLE_USER_HOME="$root\.gradle-user"; Set-Location $root
.\gradlew.bat :androidApp:assembleRelease
# androidApp\build\outputs\apk\release\androidApp-release.apk
```
Скопирован в `dist/MoneyStat-X.Y.Z.apk` + `dist/MoneyStat-X.Y.Z.apk.sha256`.

**Подпись.** Release подписывается `keystore.properties` → `.tools/secrets/moneystat-release.keystore` (**JKS**, стабильный ключ `CN=MoneyStat`). Файлы **НЕ в Git** (`.gitignore`). **Сделайте бэкап keystore + keystore.properties** — потеря ключа = невозможность обновить уже установленное приложение. Проверка: `apksigner verify --print-certs dist\MoneyStat-X.Y.Z.apk`.

### Установка на телефон

1. Скачать `MoneyStat-X.Y.Z.apk`. 2. Разрешить «установку из неизвестных источников» для приложения-источника. 3. Открыть APK. Подпись стабильна → обновления поверх работают.

## Обновления с GitHub (в приложении)

Порт проверенной схемы Online-Challenges:

- `update/GitHubUpdate.kt`: `GET https://api.github.com/repos/RomanLyavin/MoneyStat/releases/latest`, публичный репо **без токена**, поле `assets`, `.apk`, `normalizeTag`, `isNewer` (`compareVersions`), `downloadApk` (HTTPS, лимит 80 МБ), `User-Agent`, `X-GitHub-Api-Version`.
- `update/ApkVerifier.kt`: **сверка подписи**, `packageName` и `versionCode` скачанного APK с установленным **перед установкой**; дополнительно сверяется `sha256` с ассетом `.apk.sha256` из релиза.
- `update/UpdateState.kt` + `UpdateViewModel.kt`; `REQUEST_INSTALL_PACKAGES`; `FileProvider` `${applicationId}.fileprovider`, `xml/file_paths.xml` `cache-path updates`; `ACTION_MANAGE_UNKNOWN_APP_SOURCES`.
- Кнопки: **«О программе» → «Обновить»**, и **«Обновить (GitHub)»**.

**Критично:** новый APK должен быть подписан **тем же keystore** (см. выше), `versionCode` должен быть **больше** установленного, `applicationId` тот же. Web-версия обновляется перезагрузкой свежей сборки / передеплоем Pages.

## Выкладка на GitHub

```powershell
git init -b main; git add .; git commit -m "MoneyStat 1.0.0"
gh repo create RomanLyavin/MoneyStat --public --source=. --remote=origin --push
git tag v1.0.0; git push origin v1.0.0
gh release create v1.0.0 dist/MoneyStat-1.0.0.apk dist/MoneyStat-1.0.0.apk.sha256 `
  --title "MoneyStat 1.0.0" --notes-file docs/RELEASING.md
# web artifacts + отдельно Pages (см. .github/workflows/pages.yml / release.yml)
```
**Ничего секретного не пушить**: `keystore.properties`, `*.keystore`, `*.jks`, `.tools/`, `local.properties`, `worker/bug-report/.dev.vars`, `node_modules`, `build/`. Проверить `git check-ignore`. Публичный репо нужен для in-app обновлений **без токена**.

### CI (`.github/workflows/release.yml`)

На тег `v*`: сначала job `bug-report-worker` (`node --test`), затем `android-web` (`needs`): JDK17, тесты ядра `:core:jvmTest :core:jsNodeTest`, подпись из **GitHub Secrets** (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), `./gradlew :androidApp:assembleRelease :webApp:jsBrowserDistribution` (release с R8/shrinkResources), упаковка `dist/MoneyStat-X.Y.Z.apk` + `.sha256` + `web.zip` + `web.zip.sha256`, `gh release create`. Permissions минимальные (job worker — только `contents: read`, job android-web — `contents: write`), actions закреплены по SHA.

## «поделиться багом» (github-bug-report-worker)

Схема `github-bug-report-worker` (`worker/bug-report/`, тесты `node --test`), **клиент не содержит токен.** Секреты только в Cloudflare. Разрешённые вложения `.png .jpg .jpeg .webp .txt .log .json`, ≤10 файлов, суммарно ≤10 МБ, комментарий ≤20000, `settings` ≤4 КБ, валидный email, ветка `bug-reports`, Git Data API, best-effort rate limit 10 отчётов/10 мин на IP. Внутренние ошибки клиенту не раскрываются. Кнопки `поделиться багом`. **Не хардкодить версию.**

**Статус: worker задеплоен** (`https://moneystat-bug-report.trackfix-bug-report.workers.dev`), endpoint вписан в Android и Web, отправка проверена созданием issue с вложением. Повторный деплой (если нужно):

```powershell
# GitHub App (settings/apps/new): perms Issues=RW, Contents=RW; install на репо; PKCS#8 PEM.
# скопируйте .dev.vars.example -> .dev.vars (НЕ в Git); заполните.
Set-Location worker/bug-report
npx wrangler secret put GITHUB_CLIENT_ID
npx wrangler secret put GITHUB_APP_ID
npx wrangler secret put GITHUB_INSTALLATION_ID
npx wrangler secret put GITHUB_PRIVATE_KEY
npx wrangler deploy
```
Затем вписать выданный `https://moneystat-bug-report.<subdomain>.workers.dev`:
- Android `strings.xml` → `bug_report_endpoint`;
- Web `Main.kt` → `BUG_REPORT_ENDPOINT`.
(Уже вписано: `https://moneystat-bug-report.trackfix-bug-report.workers.dev`.)
**Проверки:** `OPTIONS→204`, `POST без файлов→400`, отправка 1 файла→issue, вложения `reports/<N>/`, поля comment/email/client/version/mode/settings, ответ `{ok,issueNumber,issueUrl}`.

## О программе / Поддержать

- «О программе»: MoneyStat, версия, разработчик Лявин Роман, `lyrv@t-inform.ru`, GitHub, «Обновить», `поделиться багом`.
- «Поддержать»: `donate.jpg`, `https://t.tb.ru/pm_short/AOdA22MAdsS`.

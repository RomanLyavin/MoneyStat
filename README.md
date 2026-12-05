# MoneyStat — простенький учёт финансов (Android + Web)

**🌐 Веб-версия: https://romanlyavin.github.io/MoneyStat/** · Android APK: [GitHub Releases](https://github.com/RomanLyavin/MoneyStat/releases/latest)

Табличка «доходы / расходы / итого». Доходы и расходы — произвольные строки. Валюта **RUB**, язык интерфейса **русский**.

**v1.1.0**: тёмная тема; порядок блоков (движение по месяцам → добавление (свёрнуто) → итого → таблица → о программе); 3/6/12 мес.; **редактирование** строк; дата окончания вместо «срока»; бессрочный вклад; убран дубль даты начисления.

**v1.2.0**: «Планово/Фактически» (факт по месяцу переопределяет план); проценты-строки (вклад/кредит) **не идут в Доходы/Расходы по сумме** — только проценты **помесячно**; итоги процентов за месяц; календарный выбор дат на Android; исправлены переносы/кнопки в Android и Web; «Проценты (вклад / кредит)» в одну строку.

**v1.3.0**: тело вклада/кредита добавляется **один раз** (исправлено 24 500 вместо 12 250 при 1 000 000 ₽ @14,7%); «Итого» — 4 поля текущего месяца (**Сумма вначале / Доходы / Расходы / Сумма в конце**); кнопки экспорта/импорта внизу блока «Таблица»; убрана колонка «Начисление»; подписи «Период.», «%», «Вид», «%/мес»; удаление только в редакторе строки.

**v1.4.0**: «Сумма в начале» = тело вклада/кредита + уже начисленные проценты (первый неполный месяц — по дням: `1000000*0,147*4/365 = 1 610,96 ₽`); «Доходы/Расходы» месяца — без тела; «Сумма в конце» = в начале + доходы − расходы (+ тело, начавшееся в этом месяце). Переименовано «Сумма вначале» → «Сумма в начале».

**v1.5.0**: месяц закрытия вклада/кредита теперь входит в расчёт (раньше давал 0,00 ₽); «%/мес» всегда показывается как помесячный расчёт независимо от режима (в месяце открытия/закрытия — по дням); сортировка строк в таблице (по умолчанию доходы по алфавиту, затем расходы; стрелки ▲▼ меняют порядок и сохраняются).

**v1.6.0**: строгое тождество `Сумма в конце = Сумма в начале + Доходы − Расходы`; проценты с режимом «в конце срока» (AT_END) попадают в доход **месяца закрытия** целиком; округление начислений по месяцам (суммы сходятся копейка в копейку).

## Возможности

- Добавление/удаление строк доходов и расходов.
- **Периодичность**: `ежемесячно` (сетка по месяцам; опц. дата начала) / `разово` (+ дата).
- **Сумма** в рублях (до копейки).
- Доход «**вклад**» / расход «**проценты**» (ипотека/кредит):
  - **годовая** ставка %;
  - режим начисления: `помесячно` / `ежедневно` / `в конце срока`;
  - **срок в месяцах** + дата начала; конец вычисляется;
  - простые проценты; база — накопленный взносами капитал; **тело не погашается**.
- **Итого по сумме**: Σ доходы − Σ расходы.
- **Итого с процентами** (за весь срок): + начисленные % доходов − начисленные % расходов.
- **Прогноз за месяц**: чистый поток следующего календарного месяца.
- **Помесячная сетка** (12 мес.).
- **Локальное хранение** + **импорт/экспорт JSON/CSV**. Без сервера/аккаунтов/синхронизации.
- Расчётное **ядро `core`** общее для Android и Web (Kotlin Multiplatform), покрыто тестами.

Полная семантика расчётов и осознанные упрощения — **`docs/SEMANTICS.md`**.

## Архитектура

```
MoneyStat/
  core/        # Kotlin Multiplatform: модель + движок расчётов + JSON/CSV + тесты (commonMain; jvm + js)
  androidApp/  # Android: Kotlin + Jetpack Compose + Material3, MVVM (ViewModel + StateFlow); локальный JSON; SAF
  webApp/      # Kotlin/JS (браузер): HTML + localStorage; импорт/экспорт; один экран
  docs/        # SEMANTICS.md, VERIFICATION.md
```

Версии (проверено реальной сборкой): **Kotlin 2.0.21**, **AGP 8.7.3**, **Gradle 8.9** (wrapper),
**JDK 17** (см. ниже), **compileSdk/targetSdk 35**, **minSdk 26**, **Compose BOM 2024.09.00**,
**Compose-плагин 2.0.21**, Android SDK `android-35`, **Kotlin/JS** + Node (KGP сам ставит Node, `kotlin.js.yarn=false`).
Документация библиотек сверена через **Context7** перед написанием кода.

## Сборка

Требуется сеть (скачивание Gradle/Node/зависимостей) и **Android SDK**.

### Где JDK 17 и SDK

- JDK 17 используется только для сборки. В этом проекте он скачан в `.tools/jdk` (не в систему).
- Android SDK: путь в `local.properties` → `sdk.dir=...` (или `ANDROID_HOME`). **Никаких секретов** в `local.properties`.
- Изолированный кеш Gradle: `GRADLE_USER_HOME=.gradle-user`.

### PowerShell (Windows)

```powershell
$root = 'E:\Ai\OpenCode\MoneyStat'
$env:JAVA_HOME   = "$root\.tools\jdk"                 # JDK 17 (или свой JDK 17)
$env:GRADLE_USER_HOME = "$root\.gradle-user"
$env:ANDROID_HOME = 'E:\Ai\OpenCode_APK\.tools\android-sdk'   # свой Android SDK
Set-Location $root
```

**Ядро (тесты):**
```powershell
.\gradlew.bat :core:jvmTest :core:jsNodeTest
```

**Android:**
```powershell
.\gradlew.bat :androidApp:assembleDebug
# APK: androidApp\build\outputs\apk\debug\androidApp-debug.apk
# эмулятор/устройство:
adb install -r androidApp\build\outputs\apk\debug\androidApp-debug.apk
adb shell am start -n moneystat.android/.MainActivity
```

**Web:**
```powershell
.\gradlew.bat :webApp:jsBrowserDistribution
# вывод: webApp\build\dist\js\productionExecutable\  (index.html + webApp.js)
# откройте index.html в браузере или раздайте статикой
```

### Загрузки (честно)

При первой сборке скачиваются: дистрибутив Gradle 8.9, артефакты Kotlin/AGP/Compose, Node (KGP), npm-пакеты (Kotlin/JS).
В **этом** проекте дополнительно скачан **JDK 17 → `.tools/jdk`**. Ничего не ставится в систему, ничего не публикуется,
**секреты не создаются/не коммитятся**. Готовый **Android SDK** используется только для чтения (`sdk.dir`).
Путь к `.tools/` и кешам локальный.

## Проверка

См. **`docs/VERIFICATION.md`**: ядро тесты на JVM + JS (основной путь / граничный / ошибочный сценарии),
сборка Android + запуск на эмуляторе `startline_avd`, сборка Web + проверка во встроенном браузере.

## Известные ограничения v1

- Срок/начисление для процентов — месячная сетка; дневное начисление считается с базой на весь месяц.
- Кредит/ипотека: **без погашения тела / без аннуитета / без уменьшения базы**.
- Нет капитализации начисленных процентов; нет часовых поясов; одна валюта.
- Итого по сумме считает сумму строки один раз (динамика по месяцам — в сетке/прогнозе).
- Нет синхронизации Android↔Web; перенос через импорт/экспорт.


## Кнопки «О программе» / «Поддержать» / «поделиться багом» (как в Online-Challenges)

- **«О программе»**: версия (`BuildConfig.VERSION_NAME/VERSION_CODE` Android / `WEB_VERSION` Web), разработчик **Лявин Роман**, `lyrv@t-inform.ru`, ссылка на репозиторий, **«Обновить»**, **«поделиться багом»**.
- **«Поддержать»**: `donate.jpg`, `https://t.tb.ru/pm_short/AOdA22MAdsS`.
- **«поделиться багом»**: Android — полный **github-bug-report-worker** (см. `worker/bug-report/`, навык `github-bug-report-worker`, `bug_report_endpoint`); Web — заполненный GitHub issue. **Никаких токенов в клиенте.**

## Обновления с GitHub

- Порт `GitHubUpdate`/`ApkVerifier`/`UpdateState` + `REQUEST_INSTALL_PACKAGES` + `FileProvider`. **«О программе» → «Обновить»** или **«Обновить (GitHub)**» проверяет `releases/latest` `RomanLyavin/MoneyStat`, скачивает APK, **сверяет подпись**, ставит.
- **Нужен стабильный release-keystore** (не в Git; **бэкапить!**); новый `versionCode`; тот же `applicationId`. Web-версия обновляется перезагрузкой/Pages.

## Подпись APK (keystore)

`keystore.properties` + `.tools/secrets/moneystat-release.keystore` (**JKS, `CN=MoneyStat`**, **НЕ в Git**, `.gitignore`; пароли не в чат). `assembleRelease`. Проверка `apksigner verify --print-certs`. Для CI keystore → **GitHub Secrets** (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).

## Публикация (GitHub) — см. `docs/RELEASING.md`

`git tag vX.Y.Z` + `gh release create` с подписанным `dist/MoneyStat-X.Y.Z.apk` + `.sha256` + `web.zip`; **GitHub Pages** (`https://romanlyavin.github.io/MoneyStat/`); CI `.github/workflows/release.yml` + `pages.yml`. Репозиторий `https://github.com/RomanLyavin/MoneyStat`, **без секретов**. CI/деплой worker **не верифицированы вживую**.

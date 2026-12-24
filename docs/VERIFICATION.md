# Проверка (verification)

Условия: Windows 11, **JDK 17** (`.tools/jdk`, Temurin 17.0.21.1), **Gradle 8.9** wrapper,
**Kotlin 2.0.21**, **AGP 8.7.3**, **Android SDK android-35** + build-tools 35.0.0, стандартный Gradle home `C:\Users\lyrv\.gradle` (ранее использовался `.gradle-user`),
Android emulator `startline_avd` (system-image android-35 google_apis x86_64), встроенный браузер OpenCode.
Команды запускаются из корня `E:\Ai\OpenCode\MoneyStat` с `JAVA_HOME=.tools\jdk`.

## Правило ≥3 сценариев

Минимум три сценария (основной путь / граничный случай / ошибочный сценарий) покрыты автотестами ядра
(`core/src/commonTest/.../MoneyStatTest.kt`), плюс end-to-end проверки сборки/запуска обеих платформ.

### Автотесты ядра (общий код, две платформы)

```powershell
.\gradlew.bat :core:jvmTest :core:jsNodeTest
```
Результат: **BUILD SUCCESSFUL**, все тесты зелёные на **JVM** и **Kotlin/JS (Node)**.

**Основной путь** (`monthlyIncomeAndExpense_baseTotalAndForecast`, `deposit_monthlyAccrual_annualRate`,
`loanPercent_interestAddsToExpense`, `oneTimeCountsOnlyInItsMonth`, `monthlyStartDate_anchors`, `json_roundTrip`, `csv_roundTrip_andHeader`):
ежемесячные + разовые строки; итого Σ−Σ; итого с процентами; прогноз следующего месяца; вклад 1200.00 @12%/12мес = +144,00 ₽;
кредит 100000.00 @12%/12мес = −12000.00 ₽; JSON/CSV round-trip.

**Граничные случаи** (`leapYearFebruary_days`, `epochDay_knownValues`, `termOneMonth_singleAccrual`, `zeroRate_noInterest`,
`deposit_atEnd_accrual_paidOnceAtEnd`, `deposit_dailyAccrual_totalCloseToSimpleInterest`, `emptyTable_zeroTotals`,
`monthlySchedule_range`, `floorDivMod_negative`, `formatRub_basic`, `parseRub_rejectsGarbage`):
високосный год (февраль 29/28; 31→28/29 при `+1 месяц`); эпоха 1970-01-01=0; срок 1 месяц; нулевая ставка;
«в конце срока» один платёж; ежедневное начисление ≈ простые; пустая таблица; отрицательный `floorDiv`; формат `1 234,56 ₽`.

**Ошибочный сценарий** (`validation_flagsProblems`, `json_brokenInput_returnsEmpty`, `parseRub_rejectsGarbage`):
пустое имя; отрицательная сумма; отсутствие даты разовой; отрицательные/отсутствующие проценты/срок; `termMonths<1`;
битый/пустой JSON → `[]`; мусор суммы → `null`; CSV-escaping. Приложение не падает.

### Android

```powershell
.\gradlew.bat :androidApp:assembleDebug          # BUILD SUCCESSFUL -> androidApp-debug.apk
.\gradlew.bat :androidApp:testDebugUnitTest       # NO-SOURCE (логика покрыта тестами :core)
# эмулятор:
emulator -avd startline_avd -no-snapshot -no-boot-anim
adb install -r androidApp\build\outputs\apk\debug\androidApp-debug.apk
adb shell am start -n moneystat.android/.MainActivity
```
Результат: `BUILD SUCCESSFUL`; `adb install Success`; `am start` запускает `moneystat.android.MainActivity`;
`adb shell uiautomator dump` показывает реальное дерево: `MoneyStat`, форма добавления, «Итого» (`0,00 ₽`),
«Прогноз за месяц …», «Импорт/экспорт», «Движение по месяцам». Скриншот `adb exec-out screencap` сохраняется (≈160 КБ).
(Модель не умеет просматривать изображения; проверка UI — структурно через `uiautomator`.)
Единственное предупреждение на сборке было `Divider`→`HorizontalDivider` — исправлено.

### Web

```powershell
.\gradlew.bat :webApp:jsBrowserDistribution      # BUILD SUCCESSFUL
# webApp\build\dist\js\productionExecutable\index.html
```
Результат: сборка успешна; во встроенном браузере (`browser.tabs.open({path})`) страница `MoneyStat — учёт финансов`,
**нет ошибок консоли**; дерево доступности корректно; **интерактив**: заполнение «Название»/«Сумма» + «Добавить»
добавляет строку, обновляет «Доходы/Итого/Прогноз/помесячную сетку» (пример: доход 100 000,00 ₽ → везде 100 000,00 ₽).
Локальное сохранение `localStorage`; импорт/экспорт JSON/CSV. 

## Полный прогон

```powershell
.\gradlew.bat :core:jvmTest :core:jsNodeTest :androidApp:testDebugUnitTest :androidApp:assembleDebug :webApp:jsBrowserDistribution
```
Результат: **BUILD SUCCESSFUL**.

## Проверка v1.8.4

Условия: Windows 11, JDK 17 (`.tools/jdk`), Gradle 8.9, стандартный Gradle home `C:\Users\lyrv\.gradle`, встроенный браузер OpenCode.

- **Ядро (JVM + JS/Node):** `.\gradlew.bat :core:jvmTest :core:jsNodeTest` — **BUILD SUCCESSFUL**; добавлены тесты: строгий разбор дат/месяцев (хвостовые символы отклоняются), `parseRubToCents` (дробь > 2 знаков и переполнение отклоняются), глубокая вложенность JSON (5000 скобок → пусто, без падения), нефинитная ставка (`Infinity`/`NaN`), дубликаты/пустые `id` + `normalizeIds`, `principalCentsInMonth` с фактами, совпадение оптимизированного `monthlyBalances` с `balanceAtEndCents`/`monthFlow` по каждому месяцу.
- **Android unit-тесты:** `.\gradlew.bat :androidApp:testDebugUnitTest` — **BUILD SUCCESSFUL** (`GitHubUpdateTest`: normalize/compare/parseChecksum/sha256; `EntryStoreTest`: round-trip, `.bak` при повторном сохранении, восстановление из `.bak` при битом основном файле).
- **Android сборки:** `:androidApp:assembleDebug` и `:androidApp:assembleRelease` (R8 + shrinkResources) — **BUILD SUCCESSFUL**; APK versionCode 13 / versionName 1.8.4, подпись release-ключом проверена `apksigner verify`.
- **Web:** `.\gradlew.bat :webApp:jsBrowserDistribution` — **BUILD SUCCESSFUL**; встроенный браузер: страница загружается без ошибок консоли; добавление строки (100 000 ₽) обновляет «Итого», папку «(без папки)» и таблицу; тест XSS: импортированная строка с ключом `actuals` `2026-12' onclick='window.__xss=1` отображается как текст, атрибута `onclick` нет, `window.__xss` не установлен.
- **Worker:** `node --test tests/*.test.mjs` (в `worker/bug-report`) — 16/16 pass; проверены скрытие внутренних ошибок (5xx → `Bug report service error`), лимиты файлов/`settings`, экранирование backticks в `settings`, санитизация имён, отклонение `.exe`.
- **Ошибочные сценарии:** битый JSON/большой файл импорта отклоняются с сообщением; несовпадение `.sha256`/подписи/versionCode при обновлении отклоняет установку; при недоступном хранилище Web показывает предупреждение и откатывает импорт.

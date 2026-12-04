# Проверка (verification)

Условия: Windows 11, **JDK 17** (`.tools/jdk`, Temurin 17.0.21.1), **Gradle 8.9** wrapper,
**Kotlin 2.0.21**, **AGP 8.7.3**, **Android SDK android-35** + build-tools 35.0.0, `GRADLE_USER_HOME=.gradle-user`,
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

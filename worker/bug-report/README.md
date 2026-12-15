# MoneyStat bug-report Worker

Cloudflare Worker для кнопки «поделиться багом» в MoneyStat (Android). Принимает
multipart POST, создаёт публичный GitHub issue в `RomanLyavin/MoneyStat` и
коммитит вложения в ветку `bug-reports`, после чего добавляет ссылки в тело issue.

## GitHub App

Создайте GitHub App с правами репозитория:

- Issues: read and write
- Contents: read and write

Установите App на `RomanLyavin/MoneyStat`. Нужны:

- Client ID (рекомендуемый JWT issuer, `Iv1....`)
- App ID (fallback)
- Installation ID
- приватный ключ (PKCS#8 PEM без шифрования)

Worker использует `GITHUB_CLIENT_ID` как `iss` JWT, если он задан, иначе
`GITHUB_APP_ID`. Приватный ключ в Cloudflare задаётся как secret
`GITHUB_PRIVATE_KEY` (PKCS#8, можно в одну строку с `\n`).

## Локальные секреты

Скопируйте `.dev.vars.example` в `.dev.vars` и заполните значения. `.dev.vars`
игнорируется Git и не должен попадать в репозиторий. Для задеплоенного Worker
значения задаются секретами Cloudflare:

```powershell
npx wrangler secret put GITHUB_CLIENT_ID
npx wrangler secret put GITHUB_APP_ID
npx wrangler secret put GITHUB_INSTALLATION_ID
npx wrangler secret put GITHUB_PRIVATE_KEY
```

Публичные переменные (`GITHUB_OWNER`, `GITHUB_REPO`, `BUG_REPORT_BRANCH`) лежат
в `wrangler.toml`.

## Настройка и деплой

```powershell
# Мастер: находит .pem, пишет .dev.vars, секреты Cloudflare и деплоит
powershell -ExecutionPolicy Bypass -File .\worker\bug-report\setup-bug-report.ps1 `
  -AppId 123456 -SetCloudflareSecrets -InjectIntoClients

# Тесты
cd worker/bug-report
node --test tests/*.test.mjs

# Ручной деплой
npx wrangler deploy
```

После деплоя URL Worker прописывается в:

- `androidApp/src/main/res/values/strings.xml` → `bug_report_endpoint`
- `webApp/src/commonMain/kotlin/moneystat/web/Main.kt` → `BUG_REPORT_ENDPOINT`

## Ограничения и поведение

- Разрешённые расширения: `.png .jpg .jpeg .webp .txt .log .json`.
- Не более 10 файлов, суммарный размер до 10 МБ, комментарий до 20 000
  символов, `settings` до 4 КБ.
- Email и комментарий публикуются в issue (пользователь предупреждён в UI).
- Файлы сохраняются в `reports/<issue number>/` ветки `bug-reports`.
- Ответ: `{ "ok": true, "issueNumber": N, "issueUrl": "..." }`.
- Внутренние ошибки GitHub/конфигурации клиенту не раскрываются (общий
  `Bug report service error`).
- Простейший in-memory rate limit: 10 отчётов за 10 минут на IP (в пределах
  изолята Worker); дополнительно рекомендуется включить Rate Limiting в
  Cloudflare WAF.

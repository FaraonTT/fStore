# fStore

Бэкенд — Supabase (Auth + Postgres/RLS + Storage). Секретов в приложении нет: в APK только публичный publishable key.

## Настройка
1. Supabase → SQL Editor: выполнить схему (001) и `supabase/migrations/002_music_notices_hardening.sql`.
2. Authentication → Providers → Email: **Confirm email = OFF**; включить CAPTCHA/лимиты. Если регистрация отклоняет домен — задать свой `AUTH_DOMAIN` (GitHub Variables/Secrets).
3. Владелец: `update public.profiles set role='owner' where username='ВАШ_НИК';`
4. GitHub → Settings → Secrets: `KEYSTORE_B64`, `KS_PASS` (новые!), необязательно `SUPABASE_URL`, `SUPABASE_KEY`, `AUTH_DOMAIN`.
5. Никогда не добавляйте `service_role` / `sb_secret_` ключи в приложение или репозиторий. Старый `FSTORE_TOKEN` отозвать.

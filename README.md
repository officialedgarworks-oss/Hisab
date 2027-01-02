# Hisab-হিসাব

Bilingual (Bangla & English) personal finance manager and digital financial journal for Android by **ZaFa**.

## Project Identity

- **App Name:** Hisab-হিসাব
- **Developer / Brand:** ZaFa
- **Android `applicationId` / `namespace`:** `com.zafa.hisab`
- **Repository:** https://github.com/officialedgarworks-oss/Hisab
- **Website:** https://officialedgarworks-oss.github.io/Hisab/

## Key Features

- Offline-first ledger, accounts/wallets, budgets, savings goals, and debt tracking (Room database)
- Bilingual English & Bangla UI with customizable fonts and themes
- Supabase Auth Kotlin SDK (Native Google Sign-In via Credential Manager + ID Token, plus Email/Password)
- Hardware-backed Android Keystore AES-256-GCM encrypted session storage
- Supabase Postgres cloud sync, social splitting, friend reminders, and Storage avatars
- Hisab AI & Budget AI powered through a server-side Supabase Edge Function (`supabase/functions/hisab-ai`)
- Monthly A4 bilingual PDF report export & sharing
- Biometric / PIN lock, local reminders, and optional rewarded unlocks

## Supabase Setup

1. **Create tables & RLS policies:** Open **Supabase Dashboard → SQL Editor → New query**, paste `supabase/schema.sql`, and run it.
2. **Configure Auth providers:**
   - Enable **Email** under **Authentication → Providers**.
   - Enable **Google** under **Authentication → Providers** using your Google OAuth **Web Application** Client ID & Client Secret (and configure an **Android** OAuth Client in Google Cloud matching package `com.zafa.hisab` and your APK's SHA-1 fingerprint).
3. **Deploy Hisab AI Edge Function:**
   ```bash
   supabase secrets set GEMINI_API_KEY=your_gemini_api_key
   supabase functions deploy hisab-ai
   ```
4. **Configure app credentials:** Add `SUPABASE_URL`, `SUPABASE_ANON_KEY`, and `GOOGLE_WEB_CLIENT_ID` (your **Web** OAuth Client ID, never the Android ID or Client Secret) in AI Studio **Secrets** (for preview builds) and in **GitHub Repository → Settings → Secrets and variables → Actions** (for APK releases).

## Build & Test

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

## CI/CD Workflows

- **Build & Publish Hisab APK** (`.github/workflows/build-and-publish-apk.yml`) — manual trigger; injects `SUPABASE_URL`, `SUPABASE_ANON_KEY`, and `GOOGLE_WEB_CLIENT_ID` into `.env`, runs tests, builds & verifies `com.zafa.hisab`, uploads the APK artifact, and publishes `Hisab-<version>.apk` + `SHA256SUMS.txt` to **GitHub Releases**.
- **Deploy Hisab Website to GitHub Pages** (`.github/workflows/pages.yml`) — automatically deploys `./website` to GitHub Pages on pushes to `main`.

## Licensing

Third-party font and library license notices are preserved in the repository root.

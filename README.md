# Hisab-হিসাব

Bilingual (Bangla & English) personal finance manager and digital financial journal for Android by **ZaFa**.

## Project Identity

- **App Name:** Hisab-হিসাব
- **Developer / Brand:** ZaFa
- **Android `applicationId` / `namespace`:** `com.zafa.hisab`
- **Repository:** https://github.com/officialedgarworks-oss/Hisab

## Key Features

- Offline-first ledger, accounts/wallets, budgets, savings goals, and debt tracking (Room database)
- Bilingual English & Bangla UI with customizable fonts and themes
- Google Sign-In (Credential Manager), Firebase Firestore sync, social splitting, and reminders
- Firebase Storage profile photo upload, App Check protection, and Firebase AI Logic assistant
- Monthly A4 bilingual PDF report export & sharing
- Biometric / PIN lock, notifications, and optional rewarded unlocks

## Build & Test

Place your Firebase `google-services.json` (for `com.zafa.hisab`) at `app/google-services.json`, then run:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

## CI/CD Workflows

- **Android Debug APK** (`.github/workflows/android-debug.yml`) — manual trigger; requires `GOOGLE_SERVICES_JSON_BASE64` (and optional `DEBUG_KEYSTORE_BASE64`).
- **Android Production Release** (`.github/workflows/android-release.yml`) — manual trigger; requires `GOOGLE_SERVICES_JSON_BASE64`, `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`.

## Licensing

Third-party font and library license notices are preserved in the repository root.

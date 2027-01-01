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

- **Build & Publish Hisab APK** (`.github/workflows/build-and-publish-apk.yml`) — manual trigger; runs tests, builds & verifies `com.zafa.hisab`, uploads the APK as a downloadable Actions artifact, and publishes `Hisab-<version>.apk` + `SHA256SUMS.txt` to **GitHub Releases** (automatically powering the website's **Download APK** button).
  - Required GitHub secret: `GOOGLE_SERVICES_JSON_BASE64` (Base64-encoded `google-services.json` from Firebase Console for `com.zafa.hisab`).
  - Optional GitHub secret: `DEBUG_KEYSTORE_BASE64` (for consistent debug SHA-1 signing matching Firebase Google Sign-In).
- **Deploy Hisab Website to GitHub Pages** (`.github/workflows/pages.yml`) — automatically deploys `./website` to GitHub Pages on pushes to `main`.

To encode your downloaded `google-services.json` for GitHub Secrets:

```bash
# macOS / Linux
base64 -w 0 google-services.json   # Linux
base64 -i google-services.json     # macOS

# Windows PowerShell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("google-services.json"))
```

## Licensing

Third-party font and library license notices are preserved in the repository root.

# Caption Pro AI

AI auto-captioning Android application for Urdu, Hindi, and English videos with real-time glowing reels-style caption customization and burned-in MP4 export.

## Release APK Output

- **Local Release APK Path:** `release/CaptionProAI.apk`
- **Build Command:** `bash scripts/build_release.sh` (runs `./gradlew :app:assembleRelease` or `gradle :app:assembleRelease` in CI/local environments, verifies non-zero size, and copies to `release/CaptionProAI.apk`).

## Automatic GitHub Actions Release Pipeline

The workflow at `.github/workflows/release-apk.yml` automatically:

1. Builds `:app:assembleRelease` using `./gradlew assembleRelease` (with automatic retry on transient build failures).
2. Configures release signing using GitHub Secrets (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) or an ephemeral CI keystore (`upload` alias) when secrets are not yet set.
3. Creates `release/` and copies the verified APK to `release/CaptionProAI.apk`.
4. Uploads the `.apk` directly as a downloadable GitHub Actions artifact named **`CaptionProAI-Release-APK`**.

### Downloading the APK from GitHub Actions

1. Push this repository to GitHub (or open the **Actions** tab on GitHub).
2. Select the **Build Caption Pro AI Release APK** workflow (or click **Run workflow** to trigger a manual build).
3. Open the completed workflow run and scroll to **Artifacts**.
4. Click **`CaptionProAI-Release-APK`** to download the release APK.

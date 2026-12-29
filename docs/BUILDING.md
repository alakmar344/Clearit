# Building, signing and releasing

## Requirements
- **JDK 17+**
- **Android SDK** with `platforms;android-34` and `build-tools;34.0.0`
- Point Gradle at the SDK via `ANDROID_HOME` or a git-ignored `local.properties` file containing `sdk.dir=/path/to/Android/sdk`

Always use the committed Gradle wrapper (`./gradlew`, Gradle 8.7).

## Common tasks

| Command | Result |
|---|---|
| `./gradlew testDebugUnitTest` | Runs all pure-Kotlin engine tests and Robolectric UI tests (reports in `app/build/reports/tests/`) |
| `./gradlew assembleDebug` | `app/build/outputs/apk/debug/app-debug.apk` (package `com.clearit.debug`, installs side by side with release) |
| `./gradlew assembleRelease` | `app/build/outputs/apk/release/app-release.apk` (R8-minified, resource-shrunk) |
| `./gradlew lintDebug` | Android lint |
| `./gradlew installDebug` | Build and install on a connected device/emulator |

## Versioning

The app version lives in **`version.properties`** (single source of truth):

```properties
versionName=3.0.0
versionCode=3
```

`versionName` becomes the release tag `v<versionName>` (e.g. **`v3.0.0`**). Every CI release build computes:

```text
CLEARIT_VERSION_CODE = versionCode * 10000 + GITHUB_RUN_NUMBER
```

so sequential builds of the same version always carry a strictly increasing Android `versionCode` and update in place. When starting a new release (e.g. `3.1.0`), bump both `versionName` and `versionCode` in `version.properties`.

## Release signing

`app/build.gradle.kts` reads signing credentials from environment variables:

| Variable | Meaning |
|---|---|
| `CLEARIT_KEYSTORE_FILE` | Path to the PKCS12 / `.jks` keystore |
| `CLEARIT_KEYSTORE_PASSWORD` | Keystore password |
| `CLEARIT_KEY_ALIAS` | Key alias |
| `CLEARIT_KEY_PASSWORD` | Key password |

On forks or local builds without `CLEARIT_KEYSTORE_FILE`, release builds fall back to the local debug key so they stay installable.

### Permanent signing secrets on `alakmar344/Clearit`

The upstream repository has all 4 secrets configured with a permanent **4096-bit RSA PKCS12 keystore** (alias `clearit`, valid 10,000 days):

- `CLEARIT_KEYSTORE_BASE64`
- `CLEARIT_KEYSTORE_PASSWORD`
- `CLEARIT_KEY_ALIAS`
- `CLEARIT_KEY_PASSWORD`

Public certificate SHA-256 fingerprint (safe to verify against every downloaded APK):

```text
18:64:24:EF:5A:CA:83:CD:0D:E2:65:13:90:F0:29:62:8D:FA:E9:18:EF:EB:9B:A4:A3:3A:DF:FA:D0:07:B2:6D
```

> **Never delete or overwrite these 4 GitHub secrets.** Rotating the signing key forces every user to uninstall and reinstall.

## CI workflows

The active workflows live under `.github/workflows/` (mirrored under `ci/workflows/`):

### Build Android APK ([`.github/workflows/build-apk.yml`](../.github/workflows/build-apk.yml))
Triggered on pushes to `main`/`master`, every pull request, and manual dispatch. Runs `./gradlew testDebugUnitTest` and `./gradlew assembleDebug`, uploading `unit-test-reports` and `clearit-debug-apk`.

### Release ([`.github/workflows/Release.yml`](../.github/workflows/Release.yml))
Triggered on pushes to `main`/`master`, matching `v*` tags, and manual dispatch.
1. Reads `versionName` and `versionCode` from `version.properties` and validates any `v*` tag matches.
2. Decodes and verifies the permanent release keystore from GitHub secrets — **fails immediately on `alakmar344/Clearit` if any secret is missing** instead of silently shipping a debug-signed APK.
3. Runs `./gradlew --no-daemon testDebugUnitTest assembleRelease`.
4. Copies `clearit-v<versionName>.apk`, generates `.sha256`, extracts the APK's public signing certificate SHA-256 fingerprint, and appends build metadata to `docs/releases/v<versionName>.md` (falling back to `CHANGELOG.md`).
5. Creates or updates the GitHub Release `v<versionName>` (always accessible at **[Releases → Latest](https://github.com/alakmar344/Clearit/releases/latest)**).

> Keep `.github/workflows/Release.yml` and `ci/workflows/release.yml` in sync when editing release CI.
